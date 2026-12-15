package com.tencentcloudapi.ssm.rotation.spring;

import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationPoolType;
import org.junit.Test;
import org.springframework.core.env.StandardEnvironment;

import java.lang.reflect.Method;

import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationDataSourceOptions;

import static org.junit.Assert.assertEquals;

/**
 * Spring 配置模型单元测试
 */
public class SsmRotationPropertiesTest {

    @Test
    public void testResolveSingleDataSource_shouldApplyShortcutFields() {
        SsmRotationProperties properties = new SsmRotationProperties();
        properties.setSecretName("shortcut-secret");
        properties.setPoolType(SsmRotationPoolType.HIKARI);
        properties.getDb().setIp("10.0.0.1");
        properties.getDb().setPort(3307);
        properties.getDb().setName("shortcut_db");

        SsmRotationProperties.DataSourceProperties resolved = properties.resolveSingleDataSource();

        assertEquals("shortcut-secret", resolved.getSecretName());
        assertEquals(SsmRotationPoolType.HIKARI, resolved.getPoolType());
        assertEquals("10.0.0.1", resolved.getDb().getIp());
        assertEquals(Integer.valueOf(3307), resolved.getDb().getPort());
        assertEquals("shortcut_db", resolved.getDb().getName());
        assertEquals("dataSource", resolved.getBeanName());
    }

    @Test
    public void testResolveSingleDataSource_shouldPreferDatasourceBlock() {
        SsmRotationProperties properties = new SsmRotationProperties();
        properties.setSecretName("shortcut-secret");
        properties.getDb().setIp("10.0.0.1");
        properties.getDb().setName("shortcut_db");

        SsmRotationProperties.DataSourceProperties explicit = new SsmRotationProperties.DataSourceProperties();
        explicit.setSecretName("explicit-secret");
        explicit.setPoolType(SsmRotationPoolType.DBCP);
        explicit.getDb().setIp("127.0.0.1");
        explicit.getDb().setPort(3308);
        explicit.getDb().setName("explicit_db");
        properties.setDatasource(explicit);

        SsmRotationProperties.DataSourceProperties resolved = properties.resolveSingleDataSource();

        assertEquals("explicit-secret", resolved.getSecretName());
        assertEquals(SsmRotationPoolType.DBCP, resolved.getPoolType());
        assertEquals("127.0.0.1", resolved.getDb().getIp());
        assertEquals(Integer.valueOf(3308), resolved.getDb().getPort());
        assertEquals("explicit_db", resolved.getDb().getName());
    }

    @Test
    public void testDialectDefaultPortAndExplicitOverride() throws Exception {
        SsmRotationProperties root = new SsmRotationProperties();
        SsmRotationAutoConfiguration autoConfiguration =
                new SsmRotationAutoConfiguration(new StandardEnvironment());
        Method toOptions = SsmRotationAutoConfiguration.class.getDeclaredMethod(
                "toOptions", SsmRotationProperties.class,
                SsmRotationProperties.DataSourceProperties.class);
        toOptions.setAccessible(true);

        SsmRotationProperties.DataSourceProperties pg = new SsmRotationProperties.DataSourceProperties();
        pg.getDb().setType("postgresql");
        SsmRotationDataSourceOptions defaultPort = (SsmRotationDataSourceOptions) toOptions.invoke(
                autoConfiguration, root, pg);
        assertEquals(5432, defaultPort.getPort());

        pg.getDb().setPort(3306);
        SsmRotationDataSourceOptions explicitPort = (SsmRotationDataSourceOptions) toOptions.invoke(
                autoConfiguration, root, pg);
        assertEquals(3306, explicitPort.getPort());

        SsmRotationProperties.DataSourceProperties pgAlias =
                new SsmRotationProperties.DataSourceProperties();
        pgAlias.getDb().setType("pgsql");
        SsmRotationDataSourceOptions aliasPort = (SsmRotationDataSourceOptions) toOptions.invoke(
                autoConfiguration, root, pgAlias);
        assertEquals(5432, aliasPort.getPort());

        root.getCredential().setEndpoint("ssm.internal.tencentcloudapi.com");
        root.getCredential().setStsEndpoint("sts.internal.tencentcloudapi.com");
        SsmRotationDataSourceOptions withEndpoints = (SsmRotationDataSourceOptions) toOptions.invoke(
                autoConfiguration, root, pgAlias);
        assertEquals("ssm.internal.tencentcloudapi.com", withEndpoints.getEndpoint());
        assertEquals("sts.internal.tencentcloudapi.com", withEndpoints.getStsEndpoint());
    }

    @Test
    public void testDbPropertiesEqualsAndHashCodeIgnorePortExplicitlySet() {
        SsmRotationProperties.DbProperties implicitDefault = new SsmRotationProperties.DbProperties();
        SsmRotationProperties.DbProperties explicitDefault = new SsmRotationProperties.DbProperties();
        explicitDefault.setPort(3306);

        assertEquals(implicitDefault, explicitDefault);
        assertEquals(implicitDefault.hashCode(), explicitDefault.hashCode());
    }
}
