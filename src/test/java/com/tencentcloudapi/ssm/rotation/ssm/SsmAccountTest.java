package com.tencentcloudapi.ssm.rotation.ssm;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * SsmAccount 单元测试
 */
public class SsmAccountTest {

    // ==================== 工厂方法测试 ====================

    @Test
    public void testWithPermanentCredential() {
        SsmAccount account = SsmAccount.withPermanentCredential("id", "key", "ap-guangzhou");
        assertEquals(CredentialType.PERMANENT, account.getCredentialType());
        assertEquals("id", account.getSecretId());
        assertEquals("key", account.getSecretKey());
        assertEquals("ap-guangzhou", account.getRegion());
        assertNull(account.getToken());
        assertNull(account.getRoleName());
    }

    @Test
    public void testWithTemporaryCredential() {
        SsmAccount account = SsmAccount.withTemporaryCredential("id", "key", "token", "ap-beijing");
        assertEquals(CredentialType.TEMPORARY, account.getCredentialType());
        assertEquals("id", account.getSecretId());
        assertEquals("key", account.getSecretKey());
        assertEquals("token", account.getToken());
        assertEquals("ap-beijing", account.getRegion());
    }

    @Test
    public void testWithCamRole() {
        SsmAccount account = SsmAccount.withCamRole("my-role", "ap-shanghai");
        assertEquals(CredentialType.CAM_ROLE, account.getCredentialType());
        assertEquals("my-role", account.getRoleName());
        assertEquals("ap-shanghai", account.getRegion());
        assertNull(account.getSecretId());
    }

    @Test
    public void testOidcAccountRequiresOnlyRegion() throws SsmRotationException {
        SsmAccount account = SsmAccount.withOidc("ap-shanghai");
        assertEquals(CredentialType.OIDC, account.getCredentialType());
        assertNull(account.getSecretId());
        account.validate();
    }

    @Test(expected = SsmRotationException.class)
    public void testOidcAccountRequiresRegion() throws SsmRotationException {
        SsmAccount.withOidc(null).validate();
    }

    @Test
    public void testWithEndpoint() {
        SsmAccount account = SsmAccount.withPermanentCredential("id", "key", "ap-guangzhou")
                .withEndpoint("ssm.custom.endpoint.com");
        assertEquals("ssm.custom.endpoint.com", account.getEndpoint());
    }

    @Test
    public void testWithStsEndpoint() {
        SsmAccount chained = SsmAccount.withOidc("ap-guangzhou")
                .withEndpoint("ssm.internal.tencentcloudapi.com")
                .withStsEndpoint("sts.internal.tencentcloudapi.com");
        assertEquals(CredentialType.OIDC, chained.getCredentialType());
        assertEquals("ssm.internal.tencentcloudapi.com", chained.getEndpoint());
        assertEquals("sts.internal.tencentcloudapi.com", chained.getStsEndpoint());
    }

    // ==================== 验证测试 ====================

    @Test
    public void testValidate_permanent_valid() throws SsmRotationException {
        SsmAccount account = SsmAccount.withPermanentCredential("id", "key", "ap-guangzhou");
        account.validate();
    }

    @Test(expected = SsmRotationException.class)
    public void testValidate_permanent_nullSecretId() throws SsmRotationException {
        SsmAccount account = SsmAccount.withPermanentCredential(null, "key", "ap-guangzhou");
        account.validate();
    }

    @Test(expected = SsmRotationException.class)
    public void testValidate_permanent_emptySecretKey() throws SsmRotationException {
        SsmAccount account = SsmAccount.withPermanentCredential("id", "", "ap-guangzhou");
        account.validate();
    }

    @Test(expected = SsmRotationException.class)
    public void testValidate_nullRegion() throws SsmRotationException {
        SsmAccount account = SsmAccount.withPermanentCredential("id", "key", null);
        account.validate();
    }

    @Test(expected = SsmRotationException.class)
    public void testValidate_temporary_nullToken() throws SsmRotationException {
        SsmAccount account = SsmAccount.withTemporaryCredential("id", "key", null, "ap-guangzhou");
        account.validate();
    }

    @Test(expected = SsmRotationException.class)
    public void testValidate_camRole_nullRoleName() throws SsmRotationException {
        SsmAccount account = SsmAccount.withCamRole(null, "ap-guangzhou");
        account.validate();
    }

    @Test(expected = SsmRotationException.class)
    public void testValidate_camRole_emptyRoleName() throws SsmRotationException {
        SsmAccount account = SsmAccount.withCamRole("  ", "ap-guangzhou");
        account.validate();
    }

    // ==================== toString 脱敏测试 ====================

    @Test
    public void testOidcToStringOmitsCredentialFields() {
        String value = SsmAccount.withOidc("ap-shanghai").toString();
        assertEquals("SsmAccount{credentialType=OIDC, region='ap-shanghai'}", value);
        assertFalse(value.contains("secretId"));
        assertFalse(value.contains("secretKey"));
        assertFalse(value.contains("token"));

        String withStsEndpoint = SsmAccount.withOidc("ap-shanghai")
                .withEndpoint("ssm.internal.tencentcloudapi.com")
                .withStsEndpoint("sts.internal.tencentcloudapi.com")
                .toString();
        assertEquals(
                "SsmAccount{credentialType=OIDC, region='ap-shanghai', endpoint='ssm.internal.tencentcloudapi.com', stsEndpoint='sts.internal.tencentcloudapi.com'}",
                withStsEndpoint);
    }

    @Test
    public void testToString_permanent_masksSecretKey() {
        SsmAccount account = SsmAccount.withPermanentCredential("AKID1234567890", "secretkey123", "ap-guangzhou");
        String str = account.toString();
        assertTrue(str.contains("AKID****"));
        assertTrue(str.contains("secretKey='****'"));
        assertFalse(str.contains("secretkey123"));
    }

    @Test
    public void testToString_temporary_masksToken() {
        SsmAccount account = SsmAccount.withTemporaryCredential("AKID1234567890", "key", "mytoken", "ap-guangzhou");
        String str = account.toString();
        assertTrue(str.contains("token='****'"));
        assertFalse(str.contains("mytoken"));
    }

    @Test
    public void testToString_camRole_showsRoleName() {
        SsmAccount account = SsmAccount.withCamRole("my-role", "ap-guangzhou");
        String str = account.toString();
        assertTrue(str.contains("my-role"));
        assertTrue(str.contains("CAM_ROLE"));
    }

    // ==================== 兼容性测试 ====================

    @Test
    @SuppressWarnings("deprecation")
    public void testDeprecatedConstructor() {
        SsmAccount account = new SsmAccount("id", "key", "ap-guangzhou");
        assertEquals(CredentialType.PERMANENT, account.getCredentialType());
        assertEquals("id", account.getSecretId());
    }

    @Test
    @SuppressWarnings("deprecation")
    public void testDeprecatedConstructorWithEndpoint() {
        SsmAccount account = new SsmAccount("id", "key", "ap-guangzhou", "custom.endpoint");
        assertEquals("custom.endpoint", account.getEndpoint());
    }
}
