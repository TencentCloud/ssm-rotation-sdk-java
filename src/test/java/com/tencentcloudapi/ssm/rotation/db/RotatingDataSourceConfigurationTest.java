package com.tencentcloudapi.ssm.rotation.db;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.config.DatabaseConnectionConfig;
import com.tencentcloudapi.ssm.rotation.config.RotationPolicy;
import com.tencentcloudapi.ssm.rotation.ssm.SsmAccount;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class RotatingDataSourceConfigurationTest {

    @Test
    public void invalidValidationTimeoutIsRejectedBeforeInitialization() throws Exception {
        try {
            RotatingDataSource.builder()
                    .ssmAccount(SsmAccount.withPermanentCredential("id", "key", "ap-guangzhou"))
                    .secretName("db-secret")
                    .database(DatabaseConnectionConfig.builder()
                            .databaseType("postgresql").host("pg.internal").build())
                    .rotation(RotationPolicy.builder().validationTimeoutMs(0).build())
                    .build();
            fail("Expected invalid validation timeout");
        } catch (SsmRotationException expected) {
            assertEquals(SsmRotationException.ERROR_CONFIG, expected.getErrorCode());
        }
    }
}
