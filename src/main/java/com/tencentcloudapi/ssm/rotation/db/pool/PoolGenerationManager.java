/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

package com.tencentcloudapi.ssm.rotation.db.pool;

import com.tencentcloudapi.ssm.rotation.db.CredentialRotationHandler;
import com.tencentcloudapi.ssm.rotation.ssm.AccountSnapshot;
import lombok.extern.slf4j.Slf4j;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Owns the active and draining physical pool generations.
 *
 * <p>A candidate pool is created and validated before the active reference is
 * changed. Borrowed connections remain associated with their original pool and
 * are discarded when returned after that pool starts draining.</p>
 */
@Slf4j
public final class PoolGenerationManager<T extends DataSource>
        implements DataSource, CredentialRotationHandler, AutoCloseable {

    private final Object lock = new Object();
    private final PoolFactory<T> factory;
    private final PoolLifecycle<T> lifecycle;
    private final String validationQuery;
    private final int validationTimeoutSeconds;
    private final long drainTimeoutMs;
    private final ScheduledExecutorService drainExecutor;
    private final List<Generation<T>> draining = new ArrayList<Generation<T>>();

    private volatile Generation<T> active;
    private volatile boolean closed;

    public PoolGenerationManager(T initialPool, String initialGenerationId,
                                 PoolFactory<T> factory, PoolLifecycle<T> lifecycle,
                                 String validationQuery, int validationTimeoutSeconds,
                                 long drainTimeoutMs) {
        if (initialPool == null || initialGenerationId == null || factory == null || lifecycle == null) {
            throw new IllegalArgumentException("initial pool, generation, factory and lifecycle are required");
        }
        this.active = new Generation<T>(initialPool, initialGenerationId);
        this.factory = factory;
        this.lifecycle = lifecycle;
        this.validationQuery = validationQuery;
        this.validationTimeoutSeconds = validationTimeoutSeconds;
        this.drainTimeoutMs = drainTimeoutMs;
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, r -> {
            Thread thread = new Thread(r, "SSM-Pool-Drain");
            thread.setDaemon(true);
            return thread;
        });
        // close() closes every remaining generation itself; only already-queued async closes must still run.
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        // Drain timeouts cancelled after an early close leave the queue instead of pinning the generation.
        executor.setRemoveOnCancelPolicy(true);
        this.drainExecutor = executor;
    }

    @Override
    public void prepareAndSwitch(AccountSnapshot currentSnapshot, AccountSnapshot candidateSnapshot,
                                 String currentGenerationId, String candidateGenerationId) throws Exception {
        T candidatePool = factory.create(candidateSnapshot, candidateGenerationId);
        boolean accepted = false;
        Generation<T> previous;
        boolean closeNow;
        try {
            validate(candidatePool);
            synchronized (lock) {
                ensureOpen();
                previous = active;
                if (!previous.id.equals(currentGenerationId)) {
                    throw new IllegalStateException("Pool generation changed while preparing candidate");
                }
                previous.draining = true;
                active = new Generation<T>(candidatePool, candidateGenerationId);
                draining.add(previous);
                accepted = true;
                closeNow = (previous.borrowed == 0 || drainTimeoutMs == 0) && markClosed(previous);
            }
        } finally {
            if (!accepted) {
                closePoolQuietly(candidatePool, candidateGenerationId);
            }
        }
        // Pool I/O (evict / close) runs outside the lock so borrowers of the new pool are never blocked.
        if (closeNow) {
            closePoolQuietly(previous.pool, previous.id);
            return;
        }
        try {
            lifecycle.beginDrain(previous.pool);
        } catch (Exception drainError) {
            log.warn("Could not evict idle connections from generation {}: {}",
                    previous.id, drainError.getMessage());
        }
        scheduleDrainTimeout(previous);
    }

    public T getActivePool() {
        return active.pool;
    }

    public String getActiveGenerationId() {
        return active.id;
    }

    public boolean isHealthy() {
        return !closed && lifecycle.isHealthy(active.pool);
    }

    /** Validates the initial active generation during data-source construction. */
    public void validateActive() throws SQLException {
        validate(active.pool);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return borrow(null, null, false);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return borrow(username, password, true);
    }

    private Connection borrow(String username, String password, boolean explicitCredentials) throws SQLException {
        Generation<T> generation;
        synchronized (lock) {
            ensureOpenSql();
            generation = active;
            generation.borrowed++;
        }
        try {
            Connection connection = explicitCredentials
                    ? generation.pool.getConnection(username, password)
                    : generation.pool.getConnection();
            return wrap(connection, generation);
        } catch (SQLException | RuntimeException e) {
            releaseBorrow(generation);
            throw e;
        }
    }

    private Connection wrap(Connection connection, Generation<T> generation) {
        InvocationHandler handler = new ManagedConnectionHandler(connection, generation);
        return (Connection) Proxy.newProxyInstance(
                connection.getClass().getClassLoader(), new Class<?>[]{Connection.class}, handler);
    }

    private void validate(T candidatePool) throws SQLException {
        try (Connection connection = candidatePool.getConnection()) {
            if (validationQuery == null || validationQuery.trim().isEmpty()) {
                if (!connection.isValid(validationTimeoutSeconds)) {
                    throw new SQLException("Candidate pool connection validation returned false");
                }
                return;
            }
            try (Statement statement = connection.createStatement()) {
                statement.setQueryTimeout(validationTimeoutSeconds);
                statement.execute(validationQuery);
            }
        }
    }

    private void scheduleDrainTimeout(Generation<T> generation) {
        ScheduledFuture<?> timeout;
        try {
            timeout = drainExecutor.schedule(() -> {
                boolean close;
                synchronized (lock) {
                    close = markClosed(generation);
                }
                if (close) {
                    closePoolQuietly(generation.pool, generation.id);
                }
            }, drainTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // Manager is closing; close() owns the remaining generations.
            log.debug("Drain timeout not scheduled for generation {}: {}", generation.id, e.getMessage());
            return;
        }
        boolean alreadyClosed;
        synchronized (lock) {
            generation.drainTimeout = timeout;
            alreadyClosed = generation.closed;
        }
        if (alreadyClosed) {
            timeout.cancel(false);
        }
    }

    private void release(Connection connection, Generation<T> generation) throws SQLException {
        SQLException failure = null;
        try {
            if (generation.draining || generation.closed) {
                try {
                    lifecycle.discard(generation.pool, connection);
                } catch (Exception e) {
                    try {
                        connection.close();
                    } catch (SQLException closeFailure) {
                        closeFailure.addSuppressed(e);
                        failure = closeFailure;
                    }
                }
            } else {
                connection.close();
            }
        } finally {
            releaseBorrow(generation);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void releaseBorrow(Generation<T> generation) {
        boolean close;
        synchronized (lock) {
            if (generation.borrowed > 0) {
                generation.borrowed--;
            }
            close = generation.draining && generation.borrowed == 0 && markClosed(generation);
        }
        if (close) {
            closePoolAsync(generation);
        }
    }

    /** Marks a generation closed under {@link #lock}; the caller closes the pool after releasing the lock. */
    private boolean markClosed(Generation<T> generation) {
        if (generation.closed) {
            return false;
        }
        generation.closed = true;
        draining.remove(generation);
        if (generation.drainTimeout != null) {
            generation.drainTimeout.cancel(false);
        }
        return true;
    }

    /** Keeps pool shutdown off the business thread that returned the last draining connection. */
    private void closePoolAsync(Generation<T> generation) {
        try {
            drainExecutor.execute(() -> closePoolQuietly(generation.pool, generation.id));
        } catch (RejectedExecutionException e) {
            closePoolQuietly(generation.pool, generation.id);
        }
    }

    private void closePoolQuietly(T pool, String generationId) {
        try {
            lifecycle.close(pool);
        } catch (Exception e) {
            log.warn("Could not close pool generation {}: {}", generationId, e.getMessage(), e);
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("PoolGenerationManager is closed");
        }
    }

    private void ensureOpenSql() throws SQLException {
        if (closed) {
            throw new SQLException("PoolGenerationManager is closed");
        }
    }

    @Override
    public void close() {
        List<Generation<T>> toClose = new ArrayList<Generation<T>>();
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            if (markClosed(active)) {
                toClose.add(active);
            }
            for (Generation<T> generation : new ArrayList<Generation<T>>(draining)) {
                if (markClosed(generation)) {
                    toClose.add(generation);
                }
            }
        }
        for (Generation<T> generation : toClose) {
            closePoolQuietly(generation.pool, generation.id);
        }
        // Pending drain timeouts are dropped (their generations were closed above); queued async closes still run.
        drainExecutor.shutdown();
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException { return active.pool.getLogWriter(); }
    @Override
    public void setLogWriter(PrintWriter out) throws SQLException { active.pool.setLogWriter(out); }
    @Override
    public void setLoginTimeout(int seconds) throws SQLException { active.pool.setLoginTimeout(seconds); }
    @Override
    public int getLoginTimeout() throws SQLException { return active.pool.getLoginTimeout(); }
    @Override
    public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return active.pool.getParentLogger();
    }
    @Override
    public <K> K unwrap(Class<K> iface) throws SQLException {
        if (iface.isInstance(this)) { return iface.cast(this); }
        T pool = active.pool;
        if (iface.isInstance(pool)) { return iface.cast(pool); }
        return pool.unwrap(iface);
    }
    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        T pool = active.pool;
        return iface.isInstance(this) || iface.isInstance(pool) || pool.isWrapperFor(iface);
    }

    private final class ManagedConnectionHandler implements InvocationHandler {
        private final Connection delegate;
        private final Generation<T> generation;
        private final AtomicBoolean returned = new AtomicBoolean();

        private ManagedConnectionHandler(Connection delegate, Generation<T> generation) {
            this.delegate = delegate;
            this.generation = generation;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                return invokeObjectMethod(proxy, name, args);
            }
            if ("close".equals(name)) {
                // CAS so concurrent close() calls release the borrow exactly once.
                if (returned.compareAndSet(false, true)) {
                    release(delegate, generation);
                }
                return null;
            }
            if ("isClosed".equals(name) && returned.get()) {
                return true;
            }
            if ("unwrap".equals(name) && args != null && args.length == 1) {
                if (args[0] == null) {
                    throw new SQLException("Cannot unwrap to a null interface");
                }
                if (((Class<?>) args[0]).isInstance(delegate)) {
                    return ((Class<?>) args[0]).cast(delegate);
                }
            }
            if ("isWrapperFor".equals(name) && args != null && args.length == 1) {
                if (args[0] == null) {
                    return false;
                }
                if (((Class<?>) args[0]).isInstance(delegate)) {
                    return true;
                }
            }
            if (returned.get()) {
                throw new SQLException("Connection is closed");
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        /** equals/hashCode use proxy identity; toString never throws, even after close. */
        private Object invokeObjectMethod(Object proxy, String name, Object[] args) {
            if ("equals".equals(name)) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(proxy);
            }
            if (returned.get()) {
                return "ManagedConnection[closed, generation=" + generation.id + "]";
            }
            return delegate.toString();
        }
    }

    private static final class Generation<T extends DataSource> {
        private final T pool;
        private final String id;
        private int borrowed;
        // Written under lock, read without it in release().
        private volatile boolean draining;
        private volatile boolean closed;
        // Guarded by lock.
        private ScheduledFuture<?> drainTimeout;

        private Generation(T pool, String id) {
            this.pool = pool;
            this.id = id;
        }
    }
}
