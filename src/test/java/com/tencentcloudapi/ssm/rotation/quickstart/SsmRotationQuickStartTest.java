package com.tencentcloudapi.ssm.rotation.quickstart;

import com.tencentcloudapi.ssm.rotation.ssm.CredentialType;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * QuickStart 单元测试
 */
public class SsmRotationQuickStartTest {

    @Test
    public void testPortDefaultsToSelectedDialect() {
        assertEquals(5432, SsmRotationQuickStart.single().databaseType("postgresql").buildOptions().getPort());
        assertEquals(1433, SsmRotationQuickStart.single().databaseType("mssql").buildOptions().getPort());
        assertEquals(3306, SsmRotationQuickStart.single().buildOptions().getPort());
        assertEquals(6543, SsmRotationQuickStart.single().databaseType("postgresql").port(6543)
                .buildOptions().getPort());
        assertEquals(3306, SsmRotationQuickStart.single().port(3306).databaseType("postgresql")
                .buildOptions().getPort());
    }

    @Test
    public void testJdbcPropertyAfterNullJdbcProperties() {
        SsmRotationDataSourceOptions options = SsmRotationQuickStart.single()
                .jdbcProperties(null).jdbcProperty("sslmode", "verify-full").buildOptions();
        assertEquals("verify-full", options.getJdbcProperties().get("sslmode"));
    }

    @Test
    public void testSwitchToOidcClearsPreviousCredentials() {
        SsmRotationDataSourceOptions options = SsmRotationQuickStart.single()
                .temporaryCredential("id", "key", "token").oidc().buildOptions();
        assertEquals(CredentialType.OIDC, options.getCredentialType());
        assertNull(options.getSecretId());
        assertNull(options.getSecretKey());
        assertNull(options.getToken());
        assertNull(options.getRoleName());
    }

    @Test
    public void testOidcWithCustomStsEndpoint() {
        SsmRotationDataSourceOptions options = SsmRotationQuickStart.single()
                .region("ap-guangzhou")
                .oidc()
                .endpoint("ssm.internal.tencentcloudapi.com")
                .stsEndpoint("sts.internal.tencentcloudapi.com")
                .buildOptions();
        assertEquals(CredentialType.OIDC, options.getCredentialType());
        assertEquals("ssm.internal.tencentcloudapi.com", options.getEndpoint());
        assertEquals("sts.internal.tencentcloudapi.com", options.getStsEndpoint());
    }

    @Test
    public void testSingleBuilder_shouldBuildOptionsWithDefaults() {
        SsmRotationDataSourceOptions options = SsmRotationQuickStart.single()
                .region("ap-guangzhou")
                .permanentCredential("id", "key")
                .secretName("test-secret")
                .db("127.0.0.1", 3306, "testdb")
                .buildOptions();

        assertEquals(SsmRotationPoolType.DRUID, options.getPoolType());
        assertEquals("ap-guangzhou", options.getRegion());
        assertEquals("id", options.getSecretId());
        assertEquals("key", options.getSecretKey());
        assertEquals("test-secret", options.getSecretName());
        assertEquals("127.0.0.1", options.getIpAddress());
        assertEquals(3306, options.getPort());
        assertEquals("testdb", options.getDbName());
        assertNotNull(options.getDruid());
        assertNotNull(options.getHikari());
        assertNotNull(options.getDbcp());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testMultiBuilder_shouldRejectBlankName() {
        SsmRotationQuickStart.multi()
                .add(" ", SsmRotationDataSourceOptions.builder().build());
    }
}
