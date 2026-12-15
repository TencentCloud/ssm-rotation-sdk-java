package com.tencentcloudapi.ssm.rotation.spring;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationDataSourceFactory;
import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationDataSourceOptions;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.StandardEnvironment;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.withSettings;

public class SsmRotationAutoConfigurationTest {

    private final SsmRotationAutoConfiguration autoConfiguration =
            new SsmRotationAutoConfiguration(new StandardEnvironment());

    @Test
    public void multiModeWithoutPrimaryClosesCreatedDataSources() throws Exception {
        SsmRotationProperties properties = new SsmRotationProperties();
        properties.getDatasources().put("orders", new SsmRotationProperties.DataSourceProperties());
        properties.getDatasources().put("users", new SsmRotationProperties.DataSourceProperties());
        List<DataSource> created = new ArrayList<DataSource>();

        try (MockedStatic<SsmRotationDataSourceFactory> factory = mockStatic(SsmRotationDataSourceFactory.class)) {
            factory.when(() -> SsmRotationDataSourceFactory.createDataSource(any(SsmRotationDataSourceOptions.class)))
                    .thenAnswer(invocation -> {
                        DataSource dataSource = mock(DataSource.class,
                                withSettings().extraInterfaces(AutoCloseable.class));
                        created.add(dataSource);
                        return dataSource;
                    });
            try {
                autoConfiguration.ssmRotationManagedDataSources(properties);
                fail("Expected primary validation failure");
            } catch (BeanCreationException expected) {
                assertTrue(expected.getMessage().contains("primary=true"));
            }
        }
        assertEquals(2, created.size());
        for (DataSource dataSource : created) {
            verify((AutoCloseable) dataSource).close();
        }
    }

    @Test
    public void multiModePrimaryBeanDoesNotInferDestroyMethod() throws Exception {
        Method method = SsmRotationAutoConfiguration.class.getMethod(
                "ssmRotationPrimaryDataSource", SsmRotationManagedDataSources.class);
        assertEquals("", method.getAnnotation(Bean.class).destroyMethod());
    }

    @Test
    public void credentialToStringDoesNotExposeSecrets() {
        SsmRotationProperties properties = new SsmRotationProperties();
        properties.getCredential().setSecretId("AKID-visible-id");
        properties.getCredential().setSecretKey("very-secret-key");
        properties.getCredential().setToken("very-secret-token");

        String text = properties.toString();
        assertFalse(text.contains("AKID-visible-id"));
        assertFalse(text.contains("very-secret-key"));
        assertFalse(text.contains("very-secret-token"));
    }

    @Test
    public void datasourceBlockInheritsRootTimeouts() throws Exception {
        SsmRotationProperties properties = new SsmRotationProperties();
        properties.getDb().setConnectTimeoutSeconds(9);
        properties.getDb().setSocketTimeoutSeconds(11);
        properties.setDatasource(new SsmRotationProperties.DataSourceProperties());

        SsmRotationDataSourceOptions options = toOptions(properties, properties.resolveSingleDataSource());
        assertEquals(9, options.getConnectTimeoutSeconds());
        assertEquals(11, options.getSocketTimeoutSeconds());

        SsmRotationDataSourceOptions defaults = toOptions(new SsmRotationProperties(),
                new SsmRotationProperties.DataSourceProperties());
        assertEquals(5, defaults.getConnectTimeoutSeconds());
        assertEquals(5, defaults.getSocketTimeoutSeconds());
    }

    @Test
    public void invalidValidationTimeoutMsIsRejected() throws Exception {
        for (long invalid : new long[]{0L, -1L, 300001L}) {
            SsmRotationProperties.DataSourceProperties dataSource = new SsmRotationProperties.DataSourceProperties();
            dataSource.getRotation().setValidationTimeoutMs(invalid);
            try {
                toOptions(new SsmRotationProperties(), dataSource);
                fail("Expected rejection of validationTimeoutMs=" + invalid);
            } catch (SsmRotationException expected) {
                assertEquals(SsmRotationException.ERROR_CONFIG, expected.getErrorCode());
            }
        }
        SsmRotationProperties.DataSourceProperties valid = new SsmRotationProperties.DataSourceProperties();
        valid.getRotation().setValidationTimeoutMs(1500L);
        assertEquals(2, toOptions(new SsmRotationProperties(), valid).getValidationTimeoutSeconds());
    }

    @Test
    public void portAndValidationQueryDefaultToDialect() throws Exception {
        SsmRotationProperties.DataSourceProperties spi = new SsmRotationProperties.DataSourceProperties();
        spi.getDb().setType("service-loaded-test");

        SsmRotationDataSourceOptions options = toOptions(new SsmRotationProperties(), spi);
        assertEquals(15432, options.getPort());
        assertNull(options.getDruid().getValidationQuery());
        assertNull(options.getHikari().getConnectionTestQuery());
        assertNull(options.getDbcp().getValidationQuery());
    }

    private SsmRotationDataSourceOptions toOptions(SsmRotationProperties root,
                                                  SsmRotationProperties.DataSourceProperties dataSource)
            throws Exception {
        Method toOptions = SsmRotationAutoConfiguration.class.getDeclaredMethod(
                "toOptions", SsmRotationProperties.class, SsmRotationProperties.DataSourceProperties.class);
        toOptions.setAccessible(true);
        try {
            return (SsmRotationDataSourceOptions) toOptions.invoke(autoConfiguration, root, dataSource);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception) {
                throw (Exception) e.getCause();
            }
            throw e;
        }
    }
}
