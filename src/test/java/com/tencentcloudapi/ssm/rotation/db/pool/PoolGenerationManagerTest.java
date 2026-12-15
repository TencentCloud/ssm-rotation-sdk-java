package com.tencentcloudapi.ssm.rotation.db.pool;

import com.tencentcloudapi.ssm.rotation.ssm.AccountSnapshot;
import com.tencentcloudapi.ssm.rotation.ssm.DbAccount;
import org.junit.Test;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public class PoolGenerationManagerTest {

    @Test
    public void candidateIsValidatedBeforeSwitchAndOldBorrowIsDiscarded() throws Exception {
        TestDataSource initial = new TestDataSource(false);
        TestDataSource candidate = new TestDataSource(false);
        TestLifecycle lifecycle = new TestLifecycle();
        PoolGenerationManager<TestDataSource> manager = new PoolGenerationManager<TestDataSource>(
                initial, "ssm:v1", (snapshot, id) -> candidate, lifecycle,
                "SELECT 1", 2, 1000);
        manager.validateActive();

        Connection borrowedFromInitial = manager.getConnection();
        manager.prepareAndSwitch(snapshot("v1", "user_a", "pwd_a"),
                snapshot("v2", "user_b", "pwd_b"), "ssm:v1", "ssm:v2");

        assertSame(candidate, manager.getActivePool());
        assertEquals("ssm:v2", manager.getActiveGenerationId());
        assertEquals(1, candidate.validationExecutions);
        assertFalse(initial.closed);

        borrowedFromInitial.close();
        assertEquals(1, lifecycle.discarded.get());
        awaitTrue(() -> initial.closed, "old generation was not closed after last borrow returned");
        manager.close();
        assertTrue(candidate.closed);
    }

    @Test
    public void closingOldPoolDoesNotBlockBorrowFromNewPool() throws Exception {
        TestDataSource initial = new TestDataSource(false);
        TestDataSource candidate = new TestDataSource(false);
        TestLifecycle lifecycle = new TestLifecycle();
        CountDownLatch releaseClose = new CountDownLatch(1);
        lifecycle.blockClose = releaseClose;
        PoolGenerationManager<TestDataSource> manager = new PoolGenerationManager<TestDataSource>(
                initial, "ssm:v1", (snapshot, id) -> candidate, lifecycle,
                "SELECT 1", 2, 1000);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> switching = executor.submit(() -> {
                manager.prepareAndSwitch(snapshot("v1", "user_a", "pwd_a"),
                        snapshot("v2", "user_b", "pwd_b"), "ssm:v1", "ssm:v2");
                return null;
            });
            assertTrue("old pool close was not started",
                    lifecycle.closeEntered.await(5, TimeUnit.SECONDS));

            Future<Connection> borrowing = executor.submit((Callable<Connection>) manager::getConnection);
            Connection connection = borrowing.get(2, TimeUnit.SECONDS);
            assertEquals("ssm:v2", manager.getActiveGenerationId());
            connection.close();

            releaseClose.countDown();
            switching.get(5, TimeUnit.SECONDS);
            assertTrue(initial.closed);
        } finally {
            releaseClose.countDown();
            executor.shutdownNow();
            manager.close();
        }
    }

    @Test
    public void concurrentCloseOfSameConnectionReleasesBorrowOnce() throws Exception {
        int closers = 8;
        ExecutorService executor = Executors.newFixedThreadPool(closers);
        try {
            for (int i = 0; i < 300; i++) {
                TestDataSource initial = new TestDataSource(false);
                TestDataSource candidate = new TestDataSource(false);
                PoolGenerationManager<TestDataSource> manager = new PoolGenerationManager<TestDataSource>(
                        initial, "ssm:v1", (snapshot, id) -> candidate, new TestLifecycle(),
                        "SELECT 1", 2, 60000);
                Connection closedConcurrently = manager.getConnection();
                Connection stillBorrowed = manager.getConnection();
                manager.prepareAndSwitch(snapshot("v1", "user_a", "pwd_a"),
                        snapshot("v2", "user_b", "pwd_b"), "ssm:v1", "ssm:v2");

                CyclicBarrier barrier = new CyclicBarrier(closers);
                Callable<Void> closeTask = () -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    closedConcurrently.close();
                    return null;
                };
                List<Future<Void>> results = new ArrayList<Future<Void>>();
                for (int t = 0; t < closers; t++) {
                    results.add(executor.submit(closeTask));
                }
                for (Future<Void> result : results) {
                    result.get(5, TimeUnit.SECONDS);
                }
                Thread.sleep(2);
                assertFalse("old pool closed while a connection is still borrowed (iteration " + i + ")",
                        initial.closed);

                stillBorrowed.close();
                awaitTrue(() -> initial.closed, "old generation was not closed after last borrow returned");
                manager.close();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void earlyDrainCompletionCancelsPendingTimeout() throws Exception {
        TestDataSource initial = new TestDataSource(false);
        PoolGenerationManager<TestDataSource> manager = new PoolGenerationManager<TestDataSource>(
                initial, "ssm:v1", (snapshot, id) -> new TestDataSource(false), new TestLifecycle(),
                "SELECT 1", 2, 600000);
        Connection borrowed = manager.getConnection();
        manager.prepareAndSwitch(snapshot("v1", "user_a", "pwd_a"),
                snapshot("v2", "user_b", "pwd_b"), "ssm:v1", "ssm:v2");
        java.lang.reflect.Field field = PoolGenerationManager.class.getDeclaredField("drainExecutor");
        field.setAccessible(true);
        java.util.concurrent.ScheduledThreadPoolExecutor executor =
                (java.util.concurrent.ScheduledThreadPoolExecutor) field.get(manager);
        assertEquals(1, executor.getQueue().size());

        borrowed.close();
        awaitTrue(() -> initial.closed, "old generation was not closed after last borrow returned");
        awaitTrue(() -> executor.getQueue().isEmpty(), "drain timeout still queued after early close");
        manager.close();
    }

    @Test
    public void objectMethodsHonorContractBeforeAndAfterClose() throws Exception {
        PoolGenerationManager<TestDataSource> manager = new PoolGenerationManager<TestDataSource>(
                new TestDataSource(false), "ssm:v1", (snapshot, id) -> new TestDataSource(false),
                new TestLifecycle(), "SELECT 1", 2, 1000);
        Connection connection = manager.getConnection();
        Connection other = manager.getConnection();
        int hash = connection.hashCode();

        assertTrue(connection.equals(connection));
        assertFalse(connection.equals(other));
        assertFalse(connection.equals(null));

        connection.close();
        assertTrue(connection.equals(connection));
        assertEquals(hash, connection.hashCode());
        assertTrue(connection.toString().contains("closed"));
        assertTrue(connection.isClosed());

        other.close();
        manager.close();
    }

    @Test
    public void wrapperMethodsHandleNullInterfaceWithoutNpe() throws Exception {
        PoolGenerationManager<TestDataSource> manager = new PoolGenerationManager<TestDataSource>(
                new TestDataSource(false), "ssm:v1", (snapshot, id) -> new TestDataSource(false),
                new TestLifecycle(), "SELECT 1", 2, 1000);
        Connection connection = manager.getConnection();

        assertFalse(connection.isWrapperFor(null));
        try {
            connection.unwrap(null);
            fail("Expected SQLException for null interface");
        } catch (SQLException expected) {
            assertTrue(expected.getMessage().contains("null interface"));
        }

        connection.close();
        manager.close();
    }

    private static void awaitTrue(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail(message);
            }
            Thread.sleep(5);
        }
    }

    @Test
    public void rejectedCandidateLeavesCurrentGenerationActive() throws Exception {
        TestDataSource initial = new TestDataSource(false);
        TestDataSource rejected = new TestDataSource(true);
        TestLifecycle lifecycle = new TestLifecycle();
        PoolGenerationManager<TestDataSource> manager = new PoolGenerationManager<TestDataSource>(
                initial, "ssm:v1", (snapshot, id) -> rejected, lifecycle,
                "SELECT 1", 2, 1000);

        try {
            manager.prepareAndSwitch(snapshot("v1", "user_a", "pwd_a"),
                    snapshot("v2", "user_b", "pwd_b"), "ssm:v1", "ssm:v2");
            fail("Expected candidate validation failure");
        } catch (SQLException expected) {
            assertTrue(expected.getMessage().contains("validation failed"));
        }

        assertSame(initial, manager.getActivePool());
        assertEquals("ssm:v1", manager.getActiveGenerationId());
        assertFalse(initial.closed);
        assertTrue(rejected.closed);
        manager.close();
    }

    @Test
    public void drainTimeoutForceClosesBorrowedGeneration() throws Exception {
        TestDataSource initial = new TestDataSource(false);
        TestDataSource candidate = new TestDataSource(false);
        PoolGenerationManager<TestDataSource> manager = new PoolGenerationManager<TestDataSource>(
                initial, "ssm:v1", (snapshot, id) -> candidate, new TestLifecycle(),
                "SELECT 1", 2, 20);

        Connection borrowed = manager.getConnection();
        manager.prepareAndSwitch(snapshot("v1", "user_a", "pwd_a"),
                snapshot("v2", "user_b", "pwd_b"), "ssm:v1", "ssm:v2");
        Thread.sleep(80);
        assertTrue(initial.closed);
        borrowed.close();
        manager.close();
    }

    private static AccountSnapshot snapshot(String version, String user, String password) {
        return new AccountSnapshot(version, new DbAccount(user, password), System.currentTimeMillis());
    }

    private static final class TestLifecycle implements PoolLifecycle<TestDataSource> {
        private final AtomicInteger discarded = new AtomicInteger();
        private final CountDownLatch closeEntered = new CountDownLatch(1);
        private volatile CountDownLatch blockClose;
        @Override public void beginDrain(TestDataSource dataSource) { dataSource.draining = true; }
        @Override public void discard(TestDataSource dataSource, Connection connection) throws Exception {
            discarded.incrementAndGet();
            connection.close();
        }
        @Override public void close(TestDataSource dataSource) throws Exception {
            closeEntered.countDown();
            CountDownLatch block = blockClose;
            if (block != null) {
                block.await(5, TimeUnit.SECONDS);
            }
            dataSource.closed = true;
        }
        @Override public boolean isHealthy(TestDataSource dataSource) { return !dataSource.closed; }
    }

    private static final class TestDataSource implements DataSource {
        private final boolean failValidation;
        private final List<AtomicBoolean> connections =
                Collections.synchronizedList(new ArrayList<AtomicBoolean>());
        private volatile int validationExecutions;
        private volatile boolean draining;
        private volatile boolean closed;

        private TestDataSource(boolean failValidation) { this.failValidation = failValidation; }

        @Override
        public Connection getConnection() throws SQLException {
            if (closed) { throw new SQLException("pool closed"); }
            AtomicBoolean connectionClosed = new AtomicBoolean();
            connections.add(connectionClosed);
            Statement statement = (Statement) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{Statement.class}, (proxy, method, args) -> {
                        if ("execute".equals(method.getName())) {
                            validationExecutions++;
                            if (failValidation) { throw new SQLException("validation failed"); }
                            return true;
                        }
                        if ("close".equals(method.getName())) { return null; }
                        return defaultValue(method.getReturnType());
                    });
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                        if ("createStatement".equals(method.getName())) { return statement; }
                        if ("close".equals(method.getName())) { connectionClosed.set(true); return null; }
                        if ("isClosed".equals(method.getName())) { return connectionClosed.get(); }
                        if ("isValid".equals(method.getName())) { return !failValidation; }
                        return defaultValue(method.getReturnType());
                    });
        }

        @Override public Connection getConnection(String username, String password) throws SQLException {
            return getConnection();
        }
        @Override public PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(PrintWriter out) { }
        @Override public void setLoginTimeout(int seconds) { }
        @Override public int getLoginTimeout() { return 0; }
        @Override public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }
        @Override public <T> T unwrap(Class<T> iface) throws SQLException { throw new SQLException("not wrapped"); }
        @Override public boolean isWrapperFor(Class<?> iface) { return false; }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) { return null; }
        if (type == boolean.class) { return false; }
        if (type == byte.class) { return (byte) 0; }
        if (type == short.class) { return (short) 0; }
        if (type == int.class) { return 0; }
        if (type == long.class) { return 0L; }
        if (type == float.class) { return 0F; }
        if (type == double.class) { return 0D; }
        if (type == char.class) { return '\0'; }
        return null;
    }
}
