package com.tencentcloudapi.ssm.rotation.db;

import com.tencentcloudapi.ssm.rotation.db.druid.SsmRotationDruidDataSource;
import com.tencentcloudapi.ssm.rotation.db.hikari.SsmRotationHikariDataSource;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class PoolTemplatePropertiesTest {

    @Test
    public void hikariAndDruidTemplatePropertiesExcludeCredentials() throws Exception {
        assertSanitized(SsmRotationHikariDataSource.Builder.class);
        assertSanitized(SsmRotationDruidDataSource.Builder.class);
    }

    private static void assertSanitized(Class<?> builderClass) throws Exception {
        Properties source = new Properties();
        source.setProperty("sslmode", "verify-full");
        source.setProperty("USERNAME", "stale-user");
        source.setProperty("password", "stale-password");

        Method sanitize = builderClass.getDeclaredMethod("sanitize", Properties.class);
        sanitize.setAccessible(true);
        Properties result = (Properties) sanitize.invoke(null, source);

        assertEquals("verify-full", result.getProperty("sslmode"));
        assertNull(result.getProperty("USERNAME"));
        assertNull(result.getProperty("password"));
        assertEquals("stale-user", source.getProperty("USERNAME"));
    }
}
