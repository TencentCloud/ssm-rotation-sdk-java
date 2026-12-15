/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */

package com.tencentcloudapi.ssm.rotation.db;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.config.DatabaseConnectionConfig;
import com.tencentcloudapi.ssm.rotation.config.DynamicSecretRotationConfig;
import com.tencentcloudapi.ssm.rotation.dialect.DatabaseDialect;
import com.tencentcloudapi.ssm.rotation.dialect.DatabaseDialectRegistry;
import com.tencentcloudapi.ssm.rotation.ssm.AccountSnapshot;
import com.tencentcloudapi.ssm.rotation.ssm.CredentialType;
import com.tencentcloudapi.ssm.rotation.ssm.DbAccount;
import com.tencentcloudapi.ssm.rotation.ssm.SsmRequester;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dynamic database connection factory backed by the SSM current version.
 *
 * <p>JDBC behavior is provided by a {@link DatabaseDialect}. Managed pools use
 * the synchronous rotation handler to validate a candidate generation before
 * it becomes current.</p>
 *
 * @since 1.0.0
 */
@Slf4j
public class DynamicSecretRotationDb implements AutoCloseable {

    private static final String SSM_CURRENT_VERSION = "SSM_Current";
    private static final int MAX_WATCH_FAILURES = 5;
    private static final long MAX_BACKOFF_INTERVAL_MS = 300_000;
    private static final byte[] GENERATION_KEY = createGenerationKey();

    private final DynamicSecretRotationConfig config;
    private final SsmRequester ssmRequester;
    private final DatabaseConnectionConfig connectionConfig;
    private final DatabaseDialect databaseDialect;
    private final ScheduledExecutorService configuredWatchScheduler;
    private final ExecutorService credentialChangeExecutor;
    private final boolean ownsCredentialChangeExecutor;
    private final long baseWatchIntervalMs;
    private final Object watchRescheduleLock = new Object();
    private final Object credentialLock = new Object();
    private final AtomicInteger watchFailures = new AtomicInteger(0);
    private final List<CredentialChangeListener> listeners = new CopyOnWriteArrayList<CredentialChangeListener>();
    private final List<RotationListener> rotationListeners = new CopyOnWriteArrayList<RotationListener>();
    private final CopyOnWriteArrayList<CredentialRotationHandler> rotationHandlers =
            new CopyOnWriteArrayList<CredentialRotationHandler>();

    private volatile SnapshotState currentState;
    private ScheduledExecutorService scheduler;
    private volatile boolean ownsWatchScheduler;
    private volatile ScheduledFuture<?> watchFuture;
    private volatile long currentWatchIntervalMs;
    private volatile boolean closed;
    private volatile String lastError;

    public DynamicSecretRotationDb(DynamicSecretRotationConfig config) throws SsmRotationException {
        if (config == null) {
            throw new SsmRotationException(SsmRotationException.ERROR_CONFIG, "config cannot be null");
        }
        config.validate();
        this.config = config;
        this.connectionConfig = DatabaseConnectionConfig.from(config.getDbConfig());
        this.databaseDialect = new DatabaseDialectRegistry().require(connectionConfig.getDatabaseType());
        this.configuredWatchScheduler = config.getWatchScheduler();
        this.baseWatchIntervalMs = config.getWatchChangeIntervalMs();
        this.currentWatchIntervalMs = baseWatchIntervalMs;
        this.ssmRequester = new SsmRequester(config.getSsmServiceConfig());

        if (config.getSsmServiceConfig().getCredentialType() == CredentialType.TEMPORARY) {
            log.warn("Using TEMPORARY SSM credentials; the application must renew them before expiration");
        }
        loadDriver();

        ExecutorService configuredExecutor = config.getCredentialChangeExecutor();
        if (configuredExecutor == null) {
            String secretName = config.getDbConfig().getSecretName();
            this.credentialChangeExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "SSM-Listener-" + secretName);
                thread.setDaemon(true);
                return thread;
            });
            this.ownsCredentialChangeExecutor = true;
        } else {
            this.credentialChangeExecutor = configuredExecutor;
            this.ownsCredentialChangeExecutor = false;
        }

        try {
            AccountSnapshot initial = fetchAccountSnapshot();
            this.currentState = new SnapshotState(initial, generationId(initial));
            startWatcher();
        } catch (SsmRotationException | RuntimeException | Error e) {
            // close() only shuts down executors created by this instance, never caller-supplied ones.
            close();
            throw e;
        }
        log.info("Initialized database rotation, type={}, secret={}, generation={}",
                databaseDialect.id(), config.getDbConfig().getSecretName(), currentState.generationId);
    }

    public Connection getConnection() throws SQLException {
        ensureOpen();
        SnapshotState failedState = currentState;
        try {
            return createConnection(failedState.snapshot.getAccount());
        } catch (SQLException exception) {
            if (!isAuthenticationFailure(exception)) {
                throw exception;
            }
            refreshOnAuthenticationFailure(exception, failedState.generationId);
            return createConnection(currentState.snapshot.getAccount());
        }
    }

    /**
     * Refreshes a failed generation once. Concurrent failures are coalesced.
     *
     * @return true when another or newly fetched generation can be retried
     * @since 1.1.0
     */
    public boolean refreshOnAuthenticationFailure(SQLException originalException,
                                                  String failedGenerationId) throws SQLException {
        RotationTransition transition;
        synchronized (credentialLock) {
            ensureOpen();
            SnapshotState current = currentState;
            if (!current.generationId.equals(failedGenerationId)) {
                return true;
            }
            try {
                transition = prepareAndPublish(fetchAccountSnapshot(), RotationTrigger.AUTH_FAILURE);
            } catch (SsmRotationException e) {
                SQLException refreshFailure = new SQLException(
                        "Authentication failed and credential refresh also failed: " + e.getMessage(),
                        originalException);
                refreshFailure.addSuppressed(e);
                throw refreshFailure;
            } catch (Exception e) {
                SQLException switchFailure = new SQLException(
                        "Authentication failed and candidate generation was rejected: " + e.getMessage(),
                        originalException);
                switchFailure.addSuppressed(e);
                throw switchFailure;
            }
            if (transition == null) {
                throw originalException;
            }
        }
        notifyRotation(transition);
        return true;
    }

    public boolean isAuthenticationFailure(SQLException exception) {
        return databaseDialect.isAuthenticationFailure(exception);
    }

    public String buildJdbcUrl() {
        try {
            return databaseDialect.buildJdbcUrl(connectionConfig);
        } catch (SsmRotationException e) {
            throw new IllegalStateException("Cannot build JDBC URL: " + e.getMessage(), e);
        }
    }

    public Properties buildConnectionProperties(DbAccount account) throws SsmRotationException {
        return databaseDialect.buildConnectionProperties(connectionConfig, account);
    }

    public DatabaseDialect getDatabaseDialect() {
        return databaseDialect;
    }

    public String getDefaultValidationQuery() {
        return databaseDialect.defaultValidationQuery();
    }

    public String getCurrentVersionId() {
        SnapshotState state = currentState;
        return state == null ? null : state.snapshot.getVersionId();
    }

    public String getCurrentGenerationId() {
        SnapshotState state = currentState;
        return state == null ? null : state.generationId;
    }

    public AccountSnapshot getCurrentAccountSnapshot() {
        SnapshotState state = currentState;
        if (state == null) {
            return null;
        }
        AccountSnapshot snapshot = state.snapshot;
        return new AccountSnapshot(snapshot.getVersionId(), snapshot.getAccount(), snapshot.getFetchedAtEpochMs());
    }

    /**
     * Returns the current snapshot and its generation id from a single read, so they always belong
     * to the same rotation. Managed pool builders must use this instead of calling
     * {@link #getCurrentAccountSnapshot()} and {@link #getCurrentGenerationId()} separately.
     */
    public SnapshotState getCurrentSnapshotState() {
        SnapshotState state = currentState;
        if (state == null) {
            return null;
        }
        AccountSnapshot snapshot = state.snapshot;
        return new SnapshotState(new AccountSnapshot(snapshot.getVersionId(), snapshot.getAccount(),
                snapshot.getFetchedAtEpochMs()), state.generationId);
    }

    public DbAccount getCurrentAccount() {
        AccountSnapshot snapshot = getCurrentAccountSnapshot();
        return snapshot == null ? null : snapshot.getAccount();
    }

    public String getCurrentUser() {
        DbAccount account = getCurrentAccount();
        return account == null ? null : account.getUserName();
    }

    public void addCredentialChangeListener(CredentialChangeListener listener) {
        if (listener == null) {
            throw new IllegalArgumentException("listener cannot be null");
        }
        listeners.add(listener);
    }

    public boolean removeCredentialChangeListener(CredentialChangeListener listener) {
        return listeners.remove(listener);
    }

    public void addRotationListener(RotationListener listener) {
        if (listener == null) {
            throw new IllegalArgumentException("listener cannot be null");
        }
        rotationListeners.add(listener);
    }

    public boolean removeRotationListener(RotationListener listener) {
        return rotationListeners.remove(listener);
    }

    /** Registers the single managed pool associated with this rotation factory. */
    public void addCredentialRotationHandler(CredentialRotationHandler handler) {
        if (handler == null) {
            throw new IllegalArgumentException("handler cannot be null");
        }
        synchronized (credentialLock) {
            if (!rotationHandlers.isEmpty() && !rotationHandlers.contains(handler)) {
                throw new IllegalStateException("Only one managed rotation handler is supported per instance");
            }
            rotationHandlers.addIfAbsent(handler);
        }
    }

    /**
     * Registers a managed pool built from {@code handlerGenerationId}. The watcher starts before the pool
     * is registered, so a rotation published in that window is caught up here under the same lock;
     * otherwise every later switch would be rejected by the stale generation check.
     */
    void addCredentialRotationHandler(CredentialRotationHandler handler, String handlerGenerationId) {
        synchronized (credentialLock) {
            SnapshotState current = currentState;
            if (handler != null && !current.generationId.equals(handlerGenerationId)) {
                log.info("Catching up pool generation before registration, from={}, to={}",
                        handlerGenerationId, current.generationId);
                try {
                    // The handler's original snapshot is not tracked here; managed pools only use the candidate.
                    handler.prepareAndSwitch(null, current.snapshot, handlerGenerationId, current.generationId);
                } catch (Exception e) {
                    throw new IllegalStateException("Failed to catch up pool generation from "
                            + handlerGenerationId + " to " + current.generationId + ": " + e.getMessage(), e);
                }
            }
            addCredentialRotationHandler(handler);
        }
    }

    public boolean removeCredentialRotationHandler(CredentialRotationHandler handler) {
        return rotationHandlers.remove(handler);
    }

    public boolean isHealthy() {
        return !closed && watchFailures.get() < MAX_WATCH_FAILURES;
    }

    public HealthCheckResult getHealthCheckResult() {
        return new HealthCheckResult(isHealthy(), closed, getCurrentUser(), watchFailures.get(), lastError);
    }

    private Connection createConnection(DbAccount account) throws SQLException {
        try {
            return DriverManager.getConnection(buildJdbcUrl(), buildConnectionProperties(account));
        } catch (SsmRotationException e) {
            throw new SQLException("Cannot build database connection properties: " + e.getMessage(), e);
        }
    }

    private void loadDriver() throws SsmRotationException {
        try {
            Class.forName(databaseDialect.driverClassName());
        } catch (ClassNotFoundException e) {
            throw new SsmRotationException(SsmRotationException.ERROR_DB_DRIVER,
                    "JDBC driver not found for databaseType=" + databaseDialect.id()
                            + ": " + databaseDialect.driverClassName(), e);
        }
    }

    private AccountSnapshot fetchAccountSnapshot() throws SsmRotationException {
        String secretName = config.getDbConfig().getSecretName();
        AccountSnapshot snapshot = ssmRequester.getCurrentAccountSnapshot(secretName);
        // Keeps construction-mocked 1.0.x integrations and tests source-compatible.
        if (snapshot == null) {
            DbAccount account = ssmRequester.getCurrentAccount(secretName);
            if (account != null) {
                snapshot = new AccountSnapshot(null, account, System.currentTimeMillis());
            }
        }
        if (snapshot == null) {
            throw new SsmRotationException(SsmRotationException.ERROR_SSM,
                    "SSM returned an empty account snapshot");
        }
        return snapshot;
    }

    private RotationTransition prepareAndPublish(AccountSnapshot candidate,
                                                 RotationTrigger trigger) throws Exception {
        SnapshotState current = currentState;
        if (!hasChanged(current.snapshot, candidate)) {
            return null;
        }
        long startedAt = System.currentTimeMillis();
        String candidateGenerationId = generationId(candidate);
        for (CredentialRotationHandler handler : rotationHandlers) {
            handler.prepareAndSwitch(current.snapshot, candidate,
                    current.generationId, candidateGenerationId);
        }
        SnapshotState next = new SnapshotState(candidate, candidateGenerationId);
        currentState = next;
        return new RotationTransition(current, next, trigger, startedAt,
                System.currentTimeMillis() - startedAt);
    }

    private void startWatcher() throws SsmRotationException {
        String secretName = config.getDbConfig().getSecretName();
        if (configuredWatchScheduler == null) {
            scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "SSM-Watcher-" + secretName);
                thread.setDaemon(true);
                return thread;
            });
            ownsWatchScheduler = true;
        } else {
            scheduler = configuredWatchScheduler;
            ownsWatchScheduler = false;
        }
        long initialDelay = ThreadLocalRandom.current().nextLong(baseWatchIntervalMs);
        scheduleWatchOrThrow(initialDelay, baseWatchIntervalMs);
        log.info("Watcher started for secret={}, intervalMs={}", secretName, baseWatchIntervalMs);
    }

    private void watch() {
        if (closed) {
            return;
        }
        try {
            SnapshotState observedBeforeFetch = currentState;
            AccountSnapshot candidate = fetchAccountSnapshot();
            RotationTransition transition;
            synchronized (credentialLock) {
                if (closed || currentState != observedBeforeFetch) {
                    return;
                }
                transition = prepareAndPublish(candidate, RotationTrigger.WATCHER);
            }
            if (transition != null) {
                notifyRotation(transition);
            }
            int previousFailures = watchFailures.getAndSet(0);
            lastError = null;
            if (previousFailures > 0 && currentWatchIntervalMs > baseWatchIntervalMs) {
                rescheduleWatch(baseWatchIntervalMs, baseWatchIntervalMs, "watch-recovered");
            }
        } catch (Exception e) {
            int failures = watchFailures.incrementAndGet();
            lastError = e.getMessage();
            if (failures >= MAX_WATCH_FAILURES) {
                long multiplier = 1L << Math.min(failures - MAX_WATCH_FAILURES, 5);
                long backoff = Math.min(baseWatchIntervalMs * multiplier, MAX_BACKOFF_INTERVAL_MS);
                log.error("Watch failed {} times, next interval={}ms: {}", failures, backoff, e.getMessage());
                if (backoff > currentWatchIntervalMs) {
                    rescheduleWatch(backoff, backoff, "watch-failure-backoff");
                }
            } else {
                log.warn("Watch failed ({}/{}): {}", failures, MAX_WATCH_FAILURES, e.getMessage());
            }
        }
    }

    private void notifyRotation(RotationTransition transition) {
        DbAccount previous = transition.previous.snapshot.getAccount();
        DbAccount current = transition.current.snapshot.getAccount();
        RotationEvent event = new RotationEvent(
                config.getDbConfig().getSecretName(), databaseDialect.id(),
                transition.previous.generationId, transition.current.generationId,
                transition.trigger, transition.startedAtEpochMs, transition.durationMs);
        log.info("Database credential generation switched, type={}, trigger={}, from={}, to={}",
                databaseDialect.id(), transition.trigger,
                transition.previous.generationId, transition.current.generationId);
        for (CredentialChangeListener listener : listeners) {
            submitListener(() -> listener.onCredentialChanged(previous, current));
        }
        for (RotationListener listener : rotationListeners) {
            submitListener(() -> listener.onRotated(event));
        }
    }

    private void submitListener(Runnable callback) {
        Runnable guarded = () -> {
            try {
                callback.run();
            } catch (Exception e) {
                log.warn("Rotation listener failed: {}", e.getMessage(), e);
            }
        };
        try {
            credentialChangeExecutor.execute(guarded);
        } catch (RejectedExecutionException e) {
            if (!closed) {
                guarded.run();
            }
        }
    }

    private void scheduleWatchOrThrow(long initialDelayMs, long intervalMs) throws SsmRotationException {
        try {
            watchFuture = scheduler.scheduleWithFixedDelay(this::watch,
                    initialDelayMs, intervalMs, TimeUnit.MILLISECONDS);
            currentWatchIntervalMs = intervalMs;
        } catch (RejectedExecutionException e) {
            throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                    "Failed to start watcher: scheduler rejected task", e);
        }
    }

    private boolean rescheduleWatch(long initialDelayMs, long intervalMs, String reason) {
        synchronized (watchRescheduleLock) {
            if (closed || scheduler == null || scheduler.isShutdown()) {
                lastError = "Watcher reschedule skipped: scheduler is closed";
                return false;
            }
            ScheduledFuture<?> replacement;
            try {
                replacement = scheduler.scheduleWithFixedDelay(this::watch,
                        initialDelayMs, intervalMs, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException e) {
                lastError = "Watcher reschedule rejected: " + e.getMessage();
                log.error("Watcher reschedule rejected, reason={}", reason, e);
                return false;
            }
            ScheduledFuture<?> previous = watchFuture;
            watchFuture = replacement;
            currentWatchIntervalMs = intervalMs;
            if (previous != null) {
                previous.cancel(false);
            }
            return true;
        }
    }

    private static boolean hasChanged(AccountSnapshot current, AccountSnapshot candidate) {
        String currentVersion = concreteVersion(current.getVersionId());
        String candidateVersion = concreteVersion(candidate.getVersionId());
        if (currentVersion != null && candidateVersion != null && !currentVersion.equals(candidateVersion)) {
            return true;
        }
        return !current.getAccount().equals(candidate.getAccount());
    }

    private static String generationId(AccountSnapshot snapshot) {
        String version = concreteVersion(snapshot.getVersionId());
        if (version != null) {
            return "ssm:" + version;
        }
        try {
            DbAccount account = snapshot.getAccount();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(GENERATION_KEY, "HmacSHA256"));
            mac.update(account.getUserName().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            mac.update((byte) 0);
            byte[] digest = mac.doFinal(account.getPassword().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
            return "local:" + encoded.substring(0, 16);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is unavailable", e);
        }
    }

    private static String concreteVersion(String versionId) {
        if (versionId == null || versionId.trim().isEmpty()
                || SSM_CURRENT_VERSION.equalsIgnoreCase(versionId.trim())) {
            return null;
        }
        return versionId.trim();
    }

    private static byte[] createGenerationKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return key;
    }

    private void ensureOpen() throws SQLException {
        if (closed) {
            throw new SQLException("DynamicSecretRotationDb is closed");
        }
    }

    @Override
    public synchronized void close() {
        // credentialLock: an in-flight rotation finishes before close, and none starts after it.
        // watchRescheduleLock: a concurrent reschedule cannot install a new task after the cancel below.
        synchronized (credentialLock) {
            synchronized (watchRescheduleLock) {
                if (closed) {
                    return;
                }
                closed = true;
                if (watchFuture != null) {
                    watchFuture.cancel(true);
                }
            }
        }
        if (ownsWatchScheduler && scheduler != null) {
            scheduler.shutdownNow();
        }
        if (ownsCredentialChangeExecutor) {
            closeCredentialChangeExecutorQuietly();
        }
        rotationHandlers.clear();
        listeners.clear();
        rotationListeners.clear();
    }

    private void closeCredentialChangeExecutorQuietly() {
        if (credentialChangeExecutor != null && !credentialChangeExecutor.isShutdown()) {
            credentialChangeExecutor.shutdownNow();
        }
    }

    /** Immutable pair of an account snapshot and the generation id derived from it. */
    public static final class SnapshotState {
        private final AccountSnapshot snapshot;
        private final String generationId;

        SnapshotState(AccountSnapshot snapshot, String generationId) {
            this.snapshot = snapshot;
            this.generationId = generationId;
        }

        public AccountSnapshot getSnapshot() {
            return snapshot;
        }

        public String getGenerationId() {
            return generationId;
        }
    }

    private static final class RotationTransition {
        private final SnapshotState previous;
        private final SnapshotState current;
        private final RotationTrigger trigger;
        private final long startedAtEpochMs;
        private final long durationMs;

        private RotationTransition(SnapshotState previous, SnapshotState current,
                                   RotationTrigger trigger, long startedAtEpochMs, long durationMs) {
            this.previous = previous;
            this.current = current;
            this.trigger = trigger;
            this.startedAtEpochMs = startedAtEpochMs;
            this.durationMs = durationMs;
        }
    }

    @Data
    @AllArgsConstructor
    public static class HealthCheckResult {
        private boolean healthy;
        private boolean closed;
        private String currentUser;
        private int watchFailures;
        private String lastError;
    }
}
