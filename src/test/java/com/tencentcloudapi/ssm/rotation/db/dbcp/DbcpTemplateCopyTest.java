package com.tencentcloudapi.ssm.rotation.db.dbcp;

import org.apache.commons.dbcp2.BasicDataSource;
import org.junit.Test;

import com.tencentcloudapi.ssm.rotation.db.pool.PoolLifecycle;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Properties;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DbcpTemplateCopyTest {

    @Test
    public void publicTemplatePropertiesAreCopiedWithoutCredentials() throws Exception {
        BasicDataSource source = new BasicDataSource();
        source.setMaxTotal(37);
        source.setValidationQuery("SELECT 42");
        source.setUsername("stale-user");
        source.setPassword("stale-password");

        Method copyTemplate = SsmRotationDbcpDataSource.Builder.class
                .getDeclaredMethod("copyTemplate", BasicDataSource.class);
        copyTemplate.setAccessible(true);
        BasicDataSource target = (BasicDataSource) copyTemplate.invoke(null, source);

        assertEquals(37, target.getMaxTotal());
        assertEquals("SELECT 42", target.getValidationQuery());
        assertNull(target.getUsername());
        assertNull(target.getPassword());
    }

    @Test
    public void defaultFactoryReappliesConnectionPropertiesForEachGeneration() throws Exception {
        SsmRotationDbcpDataSource.Builder builder = SsmRotationDbcpDataSource.builder()
                .extraProperties(Collections.<String, Object>singletonMap(
                        "connectionProperties", "sslmode=verify-full"));
        Method create = SsmRotationDbcpDataSource.Builder.class
                .getDeclaredMethod("createConfiguredDataSource");
        create.setAccessible(true);
        BasicDataSource first = (BasicDataSource) create.invoke(builder);
        BasicDataSource second = (BasicDataSource) create.invoke(builder);

        Method getProperties = BasicDataSource.class.getDeclaredMethod("getConnectionProperties");
        getProperties.setAccessible(true);
        Properties firstProperties = (Properties) getProperties.invoke(first);
        Properties secondProperties = (Properties) getProperties.invoke(second);
        assertEquals("verify-full", firstProperties.getProperty("sslmode"));
        assertEquals("verify-full", secondProperties.getProperty("sslmode"));
    }

    @Test
    public void validationQueryFallsBackToDialectDefault() throws Exception {
        Method create = SsmRotationDbcpDataSource.Builder.class
                .getDeclaredMethod("createConfiguredDataSource", String.class);
        create.setAccessible(true);
        BasicDataSource fallback = (BasicDataSource) create.invoke(
                SsmRotationDbcpDataSource.builder(), "SELECT 1 FROM DUAL");
        BasicDataSource explicit = (BasicDataSource) create.invoke(
                SsmRotationDbcpDataSource.builder().validationQuery("SELECT 2"), "SELECT 1 FROM DUAL");
        assertEquals("SELECT 1 FROM DUAL", fallback.getValidationQuery());
        assertEquals("SELECT 2", explicit.getValidationQuery());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void closingRetiredPoolReleasesFactoryReference() throws Exception {
        Set<BasicDataSource> issuedPools = Collections.newSetFromMap(new IdentityHashMap<BasicDataSource, Boolean>());
        BasicDataSource retired = new BasicDataSource();
        issuedPools.add(retired);
        Class<?> lifecycleClass = Class.forName(SsmRotationDbcpDataSource.class.getName() + "$DbcpLifecycle");
        Constructor<?> constructor = lifecycleClass.getDeclaredConstructor(Set.class);
        constructor.setAccessible(true);
        PoolLifecycle<BasicDataSource> lifecycle = (PoolLifecycle<BasicDataSource>) constructor.newInstance(issuedPools);

        lifecycle.close(retired);

        assertTrue(retired.isClosed());
        assertFalse(issuedPools.contains(retired));
    }
}
