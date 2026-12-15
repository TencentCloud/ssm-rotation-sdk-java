package com.tencentcloudapi.ssm.rotation.db;

import com.alibaba.druid.mock.MockDriver;
import com.alibaba.druid.pool.DruidDataSource;
import com.tencentcloudapi.common.profile.ClientProfile;
import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.config.DbConfig;
import com.tencentcloudapi.ssm.rotation.config.DynamicSecretRotationConfig;
import com.tencentcloudapi.ssm.rotation.db.druid.SsmRotationDruidDataSource;
import com.tencentcloudapi.ssm.rotation.db.hikari.SsmRotationHikariDataSource;
import com.tencentcloudapi.ssm.rotation.db.pool.PoolLifecycle;
import com.tencentcloudapi.ssm.rotation.ssm.AccountSnapshot;
import com.tencentcloudapi.ssm.rotation.ssm.DbAccount;
import com.tencentcloudapi.ssm.rotation.ssm.SsmAccount;
import com.tencentcloudapi.ssm.rotation.ssm.SsmRequester;
import com.tencentcloudapi.ssm.v20190923.SsmClient;
import com.zaxxer.hikari.HikariConfig;
import org.junit.Test;
import org.mockito.MockedConstruction;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;

public class ReviewFixesRegressionTest {

    @Test
    public void staleWatchSnapshotDoesNotRollBackNewerAuthFailureRotation() throws Exception {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        AtomicReference<Runnable> watchTask = new AtomicReference<Runnable>();
        when(scheduler.scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any(TimeUnit.class)))
                .thenAnswer(inv -> {
                    watchTask.set(inv.getArgument(0));
                    return mock(ScheduledFuture.class);
                });

        CountDownLatch watcherFetchedV1 = new CountDownLatch(1);
        CountDownLatch allowWatcherContinue = new CountDownLatch(1);
        AtomicInteger callCount = new AtomicInteger(0);

        AccountSnapshot v1 = new AccountSnapshot("v1", new DbAccount("userA", "passA"), 1L);
        AccountSnapshot v2 = new AccountSnapshot("v2", new DbAccount("userB", "passB"), 2L);

        try (MockedConstruction<SsmRequester> mocked = mockConstruction(SsmRequester.class, (mock, ctx) -> {
            when(mock.getCurrentAccountSnapshot(anyString())).thenAnswer(inv -> {
                int n = callCount.incrementAndGet();
                if (n == 1) {
                    return v1; // initial fetch
                }
                if (n == 2) {
                    // Slow watcher fetches stale v1, then pauses before acquiring credentialLock
                    watcherFetchedV1.countDown();
                    assertTrue(allowWatcherContinue.await(5, TimeUnit.SECONDS));
                    return v1;
                }
                return v2; // concurrent AUTH_FAILURE fetch returns newer v2
            });
        })) {
            DbConfig dbConfig = new DbConfig();
            dbConfig.setSecretName("orders-secret");
            dbConfig.setIpAddress("127.0.0.1");
            dbConfig.setPort(3306);
            dbConfig.setDbName("orders");

            DynamicSecretRotationConfig config = DynamicSecretRotationConfig.builder()
                    .dbConfig(dbConfig)
                    .ssmServiceConfig(SsmAccount.withPermanentCredential("ak12345678", "sk-secret", "ap-guangzhou"))
                    .watchChangeIntervalMs(10_000)
                    .watchScheduler(scheduler)
                    .build();

            DynamicSecretRotationDb rotationDb = new DynamicSecretRotationDb(config);
            List<RotationEvent> events = Collections.synchronizedList(new ArrayList<RotationEvent>());
            rotationDb.addRotationListener(events::add);

            try {
                Thread watcherThread = new Thread(watchTask.get());
                watcherThread.start();
                assertTrue(watcherFetchedV1.await(5, TimeUnit.SECONDS));

                // Auth failure advances state from v1 to v2 while watcher is paused with stale v1
                assertTrue(rotationDb.refreshOnAuthenticationFailure(new SQLException("denied", "28000", 1045), "ssm:v1"));
                assertEquals("ssm:v2", rotationDb.getCurrentGenerationId());

                // Resume stale watcher; it must discard stale v1 and keep v2
                allowWatcherContinue.countDown();
                watcherThread.join(5_000);

                assertEquals("ssm:v2", rotationDb.getCurrentGenerationId());
                assertEquals("userB", rotationDb.getCurrentUser());
            } finally {
                rotationDb.close();
            }

            for (RotationEvent event : events) {
                assertTrue("Unexpected rollback to v1", !"ssm:v1".equals(event.getToGenerationId()));
            }
        }
    }

    @Test
    public void hikariTemplateRejectsCredentialPropertiesAndDoesNotMutateCallerTemplate() throws Exception {
        HikariConfig withCreds = new HikariConfig();
        withCreds.addDataSourceProperty("user", "stale-user");
        withCreds.addDataSourceProperty("password", "stale-pass");

        try (MockedConstruction<DynamicSecretRotationDb> mocked = mockConstruction(DynamicSecretRotationDb.class)) {
            try {
                SsmRotationHikariDataSource.builder()
                        .rotationConfig(DynamicSecretRotationConfig.builder().build())
                        .customHikariConfig(withCreds)
                        .build();
                fail("Expected credential properties in customHikariConfig to be rejected");
            } catch (SsmRotationException expected) {
                assertEquals(SsmRotationException.ERROR_CONFIG, expected.getErrorCode());
                assertTrue(expected.getMessage().contains("dataSourceProperties"));
            }
        }

        // Verify copyHikariConfig detaches dataSourceProperties from caller template
        HikariConfig caller = new HikariConfig();
        caller.setMaximumPoolSize(12);
        caller.addDataSourceProperty("cachePrepStmts", "true");

        Method copyMethod = SsmRotationHikariDataSource.Builder.class
                .getDeclaredMethod("copyHikariConfig", HikariConfig.class);
        copyMethod.setAccessible(true);
        HikariConfig copied = (HikariConfig) copyMethod.invoke(null, caller);

        assertNotSame(caller.getDataSourceProperties(), copied.getDataSourceProperties());
        copied.addDataSourceProperty("prepStmtCacheSize", "250");
        assertNull(caller.getDataSourceProperties().getProperty("prepStmtCacheSize"));
        assertEquals("true", copied.getDataSourceProperties().getProperty("cachePrepStmts"));
        assertEquals(12, copied.getMaximumPoolSize());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void druidDiscardDoesNotMakeActiveCountNegativeOrRecycleConnection() throws Exception {
        DruidDataSource ds = new DruidDataSource();
        ds.setDriver(MockDriver.instance);
        ds.setUrl("jdbc:mock:ssm-druid-discard-test");
        ds.setInitialSize(2);
        ds.setMinIdle(0);
        ds.setMaxActive(4);
        ds.init();

        try {
            Connection conn = ds.getConnection();
            assertEquals(1, ds.getActiveCount());
            int idleBefore = ds.getPoolingCount();

            Class<?> lifecycleClass = Class.forName(
                    SsmRotationDruidDataSource.class.getName() + "$DruidLifecycle");
            Constructor<?> ctor = lifecycleClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            PoolLifecycle<DruidDataSource> lifecycle = (PoolLifecycle<DruidDataSource>) ctor.newInstance();

            lifecycle.discard(ds, conn);

            assertEquals("activeCount must not go negative", 0, ds.getActiveCount());
            assertEquals("discarded connection must not return to idle pool", idleBefore, ds.getPoolingCount());
            assertEquals(1L, ds.getDiscardCount());
        } finally {
            ds.close();
        }
    }

    @Test
    public void ssmRequesterSetsExplicitConnectReadAndWriteTimeouts() throws Exception {
        Method createClient = SsmRequester.class.getDeclaredMethod("createSsmClient", SsmAccount.class);
        createClient.setAccessible(true);
        SsmAccount account = SsmAccount.withPermanentCredential("ak12345678", "sk-secret", "ap-guangzhou");
        SsmClient client = (SsmClient) createClient.invoke(null, account);

        ClientProfile profile = client.getClientProfile();
        assertTrue("connTimeout must be positive", profile.getHttpProfile().getConnTimeout() > 0);
        assertTrue("readTimeout must be positive (not infinite 0)", profile.getHttpProfile().getReadTimeout() > 0);
        assertTrue("writeTimeout must be positive (not infinite 0)", profile.getHttpProfile().getWriteTimeout() > 0);
        assertTrue("connTimeout should be <= 10s", profile.getHttpProfile().getConnTimeout() <= 10);
        assertTrue("readTimeout should be <= 10s", profile.getHttpProfile().getReadTimeout() <= 10);
    }
}
