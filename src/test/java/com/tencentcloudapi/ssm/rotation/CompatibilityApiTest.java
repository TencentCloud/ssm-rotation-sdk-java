package com.tencentcloudapi.ssm.rotation;

import com.tencentcloudapi.ssm.rotation.config.DbConfig;
import com.tencentcloudapi.ssm.rotation.config.DynamicSecretRotationConfig;
import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationDataSourceOptions;
import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationPoolType;
import com.tencentcloudapi.ssm.rotation.ssm.CredentialType;
import com.tencentcloudapi.ssm.rotation.ssm.SsmAccount;
import org.junit.Test;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/** Locks the public constructor descriptors shipped in 1.0.2 and 1.1.0. */
public class CompatibilityApiTest {

    @Test
    public void legacyConstructorDescriptorsRemainAvailable() throws Exception {
        assertNotNull(DbConfig.class.getConstructor(int.class, int.class, String.class,
                String.class, int.class, String.class, String.class));
        assertNotNull(DynamicSecretRotationConfig.class.getConstructor(DbConfig.class,
                SsmAccount.class, long.class, ScheduledExecutorService.class, ExecutorService.class));
        assertNotNull(SsmRotationDataSourceOptions.class.getConstructor(
                SsmRotationPoolType.class, long.class, CredentialType.class,
                String.class, String.class, String.class, String.class, String.class,
                String.class, String.class, String.class, int.class, String.class,
                String.class, int.class, int.class,
                SsmRotationDataSourceOptions.DruidOptions.class,
                SsmRotationDataSourceOptions.HikariOptions.class,
                SsmRotationDataSourceOptions.DbcpOptions.class));
        assertNotNull(SsmRotationDataSourceOptions.class.getConstructor(
                SsmRotationPoolType.class, long.class, CredentialType.class,
                String.class, String.class, String.class, String.class, String.class,
                String.class, String.class, String.class, int.class, String.class,
                String.class, int.class, int.class,
                SsmRotationDataSourceOptions.DruidOptions.class,
                SsmRotationDataSourceOptions.HikariOptions.class,
                SsmRotationDataSourceOptions.DbcpOptions.class,
                String.class, Map.class, long.class, int.class));
    }

    @Test
    public void legacyQuickStartDefaultsToMysqlPort() {
        assertEquals(3306, SsmRotationDataSourceOptions.builder().build().getPort());
        assertEquals("mysql", SsmRotationDataSourceOptions.builder().build().getDatabaseType());
    }
}
