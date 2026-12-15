package com.tencentcloudapi.ssm.rotation.db;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.db.dbcp.SsmRotationDbcpDataSource;
import com.tencentcloudapi.ssm.rotation.db.druid.SsmRotationDruidDataSource;
import com.tencentcloudapi.ssm.rotation.db.hikari.SsmRotationHikariDataSource;
import com.tencentcloudapi.ssm.rotation.config.DynamicSecretRotationConfig;
import com.tencentcloudapi.ssm.rotation.ssm.AccountSnapshot;
import com.tencentcloudapi.ssm.rotation.ssm.DbAccount;
import org.apache.commons.dbcp2.BasicDataSource;
import org.junit.Test;
import org.mockito.MockedConstruction;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PoolBuilderValidationTest {

    @Test
    public void allPoolBuildersRejectMissingRotationConfig() {
        assertMissingConfig(() -> SsmRotationDruidDataSource.builder().build());
        assertMissingConfig(() -> SsmRotationHikariDataSource.builder().build());
        assertMissingConfig(() -> SsmRotationDbcpDataSource.builder().build());
    }

    @Test(expected = IllegalArgumentException.class)
    public void dbcpFactoryCannotBeNull() {
        SsmRotationDbcpDataSource.builder().customBasicDataSourceFactory(null);
    }

    @Test
    public void templateConfigurationFailureClosesRotationDb() throws Exception {
        try (MockedConstruction<DynamicSecretRotationDb> mocked = mockConstruction(DynamicSecretRotationDb.class)) {
            try {
                SsmRotationHikariDataSource.builder()
                        .rotationConfig(DynamicSecretRotationConfig.builder().build())
                        .maximumPoolSize(0)
                        .build();
                fail("Expected invalid Hikari template");
            } catch (SsmRotationException expected) {
                assertTrue(expected.getMessage().contains("HikariDataSource"));
            }
            verify(mocked.constructed().get(0)).close();
        }
    }

    @Test
    public void dbcpInitialPoolIsClosedWhenConfigurationFails() throws Exception {
        BasicDataSource initial = new BasicDataSource();
        try (MockedConstruction<DynamicSecretRotationDb> mocked = mockConstruction(DynamicSecretRotationDb.class,
                (mock, context) -> {
                    when(mock.getCurrentSnapshotState()).thenReturn(new DynamicSecretRotationDb.SnapshotState(
                            new AccountSnapshot("v1", new DbAccount("u", "p"), 1L), "ssm:v1"));
                    when(mock.buildJdbcUrl()).thenThrow(new IllegalStateException("bad url"));
                })) {
            try {
                SsmRotationDbcpDataSource.builder()
                        .rotationConfig(DynamicSecretRotationConfig.builder().build())
                        .customBasicDataSourceFactory(() -> initial)
                        .build();
                fail("Expected configuration failure");
            } catch (SsmRotationException expected) {
                assertTrue(expected.getMessage().contains("bad url"));
            }
            assertTrue("initial BasicDataSource leaked", initial.isClosed());
            verify(mocked.constructed().get(0)).close();
        }
    }

    private static void assertMissingConfig(CheckedOperation operation) {
        try {
            operation.run();
            fail("Expected missing rotationConfig failure");
        } catch (SsmRotationException expected) {
            assertTrue(expected.getMessage().contains("rotationConfig cannot be null"));
        } catch (Exception unexpected) {
            throw new AssertionError(unexpected);
        }
    }

    private interface CheckedOperation {
        void run() throws Exception;
    }
}
