package com.tencentcloudapi.ssm.rotation.ssm;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.common.AbstractModel;
import com.tencentcloudapi.common.CommonClient;
import com.tencentcloudapi.common.Credential;
import com.tencentcloudapi.common.exception.TencentCloudSDKException;
import com.tencentcloudapi.common.profile.ClientProfile;
import com.tencentcloudapi.ssm.v20190923.SsmClient;
import com.tencentcloudapi.ssm.v20190923.models.GetSecretValueRequest;
import com.tencentcloudapi.ssm.v20190923.models.GetSecretValueResponse;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SsmRequester 单元测试
 */
public class SsmRequesterTest {

    @Test
    public void testOidcEnvironmentValidation() throws Exception {
        Method method = SsmRequester.class.getDeclaredMethod("validateOidcEnvironment", Map.class);
        method.setAccessible(true);
        String[] names = {"TKE_REGION", "TKE_PROVIDER_ID", "TKE_ROLE_ARN",
                "TKE_WEB_IDENTITY_TOKEN_FILE"};
        Map<String, String> environment = new HashMap<String, String>();
        for (String name : names) {
            environment.put(name, "configured");
        }
        method.invoke(null, environment);
        for (String name : names) {
            for (String invalid : new String[] {null, "", "  "}) {
                environment.put(name, invalid);
                try {
                    method.invoke(null, environment);
                    fail("Expected missing configuration error for " + name);
                } catch (InvocationTargetException e) {
                    SsmRotationException cause = (SsmRotationException) e.getCause();
                    assertEquals(SsmRotationException.ERROR_SSM, cause.getErrorCode());
                    assertTrue(cause.getMessage().contains(name));
                }
            }
            environment.put(name, "configured");
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void testConstructor_nullSsmAccount() {
        new SsmRequester(null);
    }

    @Test
    public void testGetCurrentAccount_withCachedClient() throws Exception {
        SsmAccount account = SsmAccount.withPermanentCredential("id", "key", "ap-guangzhou");
        SsmRequester requester = new SsmRequester(account);

        SsmClient cachedClient = mock(SsmClient.class);
        GetSecretValueResponse response = new GetSecretValueResponse();
        response.setSecretString("{\"UserName\":\"db_user\",\"Password\":\"db_pwd\"}");
        when(cachedClient.GetSecretValue(any(GetSecretValueRequest.class))).thenReturn(response);

        setCachedClient(requester, account, cachedClient);

        DbAccount dbAccount = requester.getCurrentAccount("secret-demo");
        assertEquals("db_user", dbAccount.getUserName());
        assertEquals("db_pwd", dbAccount.getPassword());

        verify(cachedClient).GetSecretValue(any(GetSecretValueRequest.class));
    }

    @Test
    public void testGetCurrentAccountSnapshot_keepsResolvedVersionId() throws Exception {
        SsmAccount account = SsmAccount.withPermanentCredential("id", "key", "ap-guangzhou");
        SsmRequester requester = new SsmRequester(account);
        SsmClient cachedClient = mock(SsmClient.class);
        GetSecretValueResponse response = new GetSecretValueResponse();
        response.setVersionId("version-42");
        response.setSecretString("{\"UserName\":\"db_user\",\"Password\":\"db_pwd\"}");
        when(cachedClient.GetSecretValue(any(GetSecretValueRequest.class))).thenReturn(response);
        setCachedClient(requester, account, cachedClient);

        AccountSnapshot snapshot = requester.getCurrentAccountSnapshot("secret-demo");
        assertEquals("version-42", snapshot.getVersionId());
        assertEquals("db_user", snapshot.getAccount().getUserName());
    }

    @Test
    public void testGetCurrentAccount_invalidSecretFormat() throws Exception {
        SsmAccount account = SsmAccount.withPermanentCredential("id", "key", "ap-guangzhou");
        SsmRequester requester = new SsmRequester(account);

        SsmClient cachedClient = mock(SsmClient.class);
        GetSecretValueResponse response = new GetSecretValueResponse();
        response.setSecretString("{\"UserName\":\"db_user\"}");
        when(cachedClient.GetSecretValue(any(GetSecretValueRequest.class))).thenReturn(response);

        setCachedClient(requester, account, cachedClient);

        try {
            requester.getCurrentAccount("secret-demo");
            fail("Expected SsmRotationException");
        } catch (SsmRotationException e) {
            assertEquals(SsmRotationException.ERROR_SSM, e.getErrorCode());
            assertNotNull(e.getMessage());
        }
    }

    @Test
    public void testGetCurrentAccount_whenSdkThrows() throws Exception {
        SsmAccount account = SsmAccount.withPermanentCredential("id", "key", "ap-guangzhou");
        SsmRequester requester = new SsmRequester(account);

        SsmClient cachedClient = mock(SsmClient.class);
        when(cachedClient.GetSecretValue(any(GetSecretValueRequest.class)))
                .thenThrow(new TencentCloudSDKException("mock sdk error"));

        setCachedClient(requester, account, cachedClient);

        try {
            requester.getCurrentAccount("secret-demo");
            fail("Expected SsmRotationException");
        } catch (SsmRotationException e) {
            assertEquals(SsmRotationException.ERROR_SSM, e.getErrorCode());
            assertNotNull(e.getCause());
        }
    }

    @Test
    public void testGetOrCreateSsmClient_returnsCachedWhenFingerprintMatches() throws Exception {
        SsmAccount account = SsmAccount.withPermanentCredential("id", "key", "ap-guangzhou");
        SsmRequester requester = new SsmRequester(account);
        SsmClient cachedClient = mock(SsmClient.class);
        setCachedClient(requester, account, cachedClient);

        Method method = SsmRequester.class.getDeclaredMethod("getOrCreateSsmClient");
        method.setAccessible(true);
        Object result = method.invoke(requester);

        assertSame(cachedClient, result);
    }

    @Test
    public void testBuildClientFingerprint_camRoleContainsRoleName() throws Exception {
        SsmAccount camRoleAccount = SsmAccount.withCamRole("role-demo", "ap-guangzhou")
                .withEndpoint("ssm.tencentcloudapi.com");
        String fingerprint = invokeBuildClientFingerprint(camRoleAccount);
        assertNotNull(fingerprint);
        assertTrue(fingerprint.contains("CAM_ROLE"));
        assertTrue(fingerprint.contains("role-demo"));
    }

    @Test
    public void testOidcFingerprintIgnoresUnrelatedCredentials() throws Exception {
        SsmAccount account = SsmAccount.withOidc("ap-guangzhou");
        String original = invokeBuildClientFingerprint(account);
        for (String name : new String[] {"roleName", "secretId", "secretKey", "token"}) {
            Field field = SsmAccount.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(account, "unused-value");
        }
        assertEquals(original, invokeBuildClientFingerprint(account));
    }

    @Test
    public void testOidcFingerprintIncludesStsEndpoint() throws Exception {
        SsmAccount defaultSts = SsmAccount.withOidc("ap-guangzhou")
                .withEndpoint("ssm.internal.tencentcloudapi.com");
        SsmAccount internalSts = SsmAccount.withOidc("ap-guangzhou")
                .withEndpoint("ssm.internal.tencentcloudapi.com")
                .withStsEndpoint("sts.internal.tencentcloudapi.com");

        String fingerprintDefault = invokeBuildClientFingerprint(defaultSts);
        String fingerprintInternal = invokeBuildClientFingerprint(internalSts);

        assertNotEquals(fingerprintDefault, fingerprintInternal);
        assertTrue(fingerprintInternal.contains("sts.internal.tencentcloudapi.com"));
    }

    @Test
    public void testResolveOidcStsEndpointPriority() {
        Map<String, String> env = new HashMap<String, String>();
        SsmAccount account = SsmAccount.withOidc("ap-guangzhou");

        assertNull(SsmRequester.resolveOidcStsEndpoint(account, env));

        env.put("TKE_STS_ENDPOINT", "  sts.env.internal.tencentcloudapi.com ");
        assertEquals("sts.env.internal.tencentcloudapi.com",
                SsmRequester.resolveOidcStsEndpoint(account, env));

        account.withStsEndpoint(" sts.config.internal.tencentcloudapi.com ");
        assertEquals("sts.config.internal.tencentcloudapi.com",
                SsmRequester.resolveOidcStsEndpoint(account, env));
    }

    @Test
    public void testOidcRequestSerializesWithoutReflectionErrors() throws Exception {
        SsmRequester.OidcAssumeRoleRequest request = new SsmRequester.OidcAssumeRoleRequest();
        request.ProviderId = "provider";
        request.WebIdentityToken = "test-token";
        request.RoleArn = "role";
        request.RoleSessionName = "session";
        request.DurationSeconds = 7200L;
        java.io.PrintStream previous = System.err;
        java.io.ByteArrayOutputStream errors = new java.io.ByteArrayOutputStream();
        try {
            System.setErr(new java.io.PrintStream(errors, true, "UTF-8"));
            String json = AbstractModel.toJsonString(request);
            com.google.gson.JsonObject parsed = new com.google.gson.JsonParser().parse(json).getAsJsonObject();
            assertEquals("provider", parsed.get("ProviderId").getAsString());
            assertEquals("test-token", parsed.get("WebIdentityToken").getAsString());
            assertEquals("role", parsed.get("RoleArn").getAsString());
            assertEquals("session", parsed.get("RoleSessionName").getAsString());
            assertEquals(7200L, parsed.get("DurationSeconds").getAsLong());
            assertEquals("", errors.toString("UTF-8"));
        } finally {
            System.setErr(previous);
        }
    }

    @Test
    public void testConfigurableOidcRoleArnProvider_usesStsEndpointAndRefreshesToken() throws Exception {
        Path tokenFile = Files.createTempFile("oidc-token-", ".jwt");
        try {
            // Mounted token files typically end with a newline; it must not reach STS.
            Files.write(tokenFile, "jwt-token-v1\n".getBytes(StandardCharsets.UTF_8));
            Map<String, String> env = new HashMap<String, String>();
            env.put("TKE_REGION", "ap-guangzhou");
            env.put("TKE_PROVIDER_ID", "prvd-123");
            env.put("TKE_ROLE_ARN", "qcs::cam::uin/10001:roleName/tke-role");
            env.put("TKE_WEB_IDENTITY_TOKEN_FILE", tokenFile.toString());

            final AtomicLong nowSeconds = new AtomicLong(1000L);
            final AtomicInteger stsCallCount = new AtomicInteger(0);
            final AtomicReference<String> capturedEndpoint = new AtomicReference<String>();
            final AtomicReference<String> capturedRegion = new AtomicReference<String>();
            final AtomicReference<String> capturedToken = new AtomicReference<String>();

            SsmRequester.ConfigurableOidcRoleArnProvider provider =
                    new SsmRequester.ConfigurableOidcRoleArnProvider("sts.internal.tencentcloudapi.com", env) {
                        @Override
                        long currentTimeSeconds() {
                            return nowSeconds.get();
                        }

                        @Override
                        CommonClient createStsClient(String region, ClientProfile clientProfile) {
                            capturedRegion.set(region);
                            capturedEndpoint.set(clientProfile.getHttpProfile().getEndpoint());
                            return new CommonClient("sts", "2018-08-13", new Credential("", ""), region, clientProfile) {
                                @Override
                                public String commonRequest(AbstractModel req, String actionName) {
                                    assertEquals("AssumeRoleWithWebIdentity", actionName);
                                    assertTrue(req.getSkipSign());
                                    SsmRequester.OidcAssumeRoleRequest oidcReq =
                                            (SsmRequester.OidcAssumeRoleRequest) req;
                                    capturedToken.set(oidcReq.WebIdentityToken);
                                    int call = stsCallCount.incrementAndGet();
                                    long exp = (call == 1) ? 2000L : 3000L;
                                    return "{\"Response\":{\"ExpiredTime\":" + exp
                                            + ",\"Expiration\":\"2026-11-21T00:00:00Z\""
                                            + ",\"Credentials\":{\"Token\":\"sts-token-" + call + "\""
                                            + ",\"TmpSecretId\":\"ak-" + call + "\""
                                            + ",\"TmpSecretKey\":\"sk-" + call + "\"}"
                                            + ",\"RequestId\":\"req-" + call + "\"}}";
                                }
                            };
                        }
                    };

            Credential credential = provider.getCredentials();
            assertEquals("sts.internal.tencentcloudapi.com", capturedEndpoint.get());
            assertEquals("ap-guangzhou", capturedRegion.get());
            assertEquals("jwt-token-v1", capturedToken.get());
            assertEquals(1, stsCallCount.get());

            // Within validity window (2000 - 1200 = 800 > 600 reservation): should not call STS again
            nowSeconds.set(1200L);
            assertEquals("ak-1", credential.getSecretId());
            assertEquals("sk-1", credential.getSecretKey());
            assertEquals("sts-token-1", credential.getToken());
            assertEquals(1, stsCallCount.get());

            // Rotate token file and enter refresh reservation window (2000 - 1500 = 500 <= 600)
            Files.write(tokenFile, "jwt-token-v2\r\n".getBytes(StandardCharsets.UTF_8));
            nowSeconds.set(1500L);
            assertEquals("ak-2", credential.getSecretId());
            assertEquals("sk-2", credential.getSecretKey());
            assertEquals("sts-token-2", credential.getToken());
            assertEquals(2, stsCallCount.get());
            assertEquals("jwt-token-v2", capturedToken.get());
        } finally {
            Files.deleteIfExists(tokenFile);
        }
    }

    @Test
    public void testConfigurableOidcRoleArnProvider_concurrentRefreshCallsStsOnceAndKeepsCredentialConsistent()
            throws Exception {
        Path tokenFile = Files.createTempFile("oidc-token-concurrent-", ".jwt");
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            Files.write(tokenFile, "jwt-token".getBytes(StandardCharsets.UTF_8));
            Map<String, String> env = new HashMap<String, String>();
            env.put("TKE_REGION", "ap-guangzhou");
            env.put("TKE_PROVIDER_ID", "prvd-123");
            env.put("TKE_ROLE_ARN", "qcs::cam::uin/10001:roleName/tke-role");
            env.put("TKE_WEB_IDENTITY_TOKEN_FILE", tokenFile.toString());

            final AtomicLong nowSeconds = new AtomicLong(1000L);
            final AtomicInteger stsCallCount = new AtomicInteger(0);

            final SsmRequester.ConfigurableOidcRoleArnProvider provider =
                    new SsmRequester.ConfigurableOidcRoleArnProvider("sts.internal.tencentcloudapi.com", env) {
                        @Override
                        long currentTimeSeconds() {
                            return nowSeconds.get();
                        }

                        @Override
                        CommonClient createStsClient(String region, ClientProfile clientProfile) {
                            return new CommonClient("sts", "2018-08-13", new Credential("", ""), region, clientProfile) {
                                @Override
                                public String commonRequest(AbstractModel req, String actionName) {
                                    int call = stsCallCount.incrementAndGet();
                                    try {
                                        // Widen the STS round-trip so unsynchronized refreshes would overlap.
                                        Thread.sleep(100L);
                                    } catch (InterruptedException e) {
                                        Thread.currentThread().interrupt();
                                    }
                                    return "{\"Response\":{\"ExpiredTime\":" + (2000L + call * 1000L)
                                            + ",\"Credentials\":{\"Token\":\"sts-token-" + call + "\""
                                            + ",\"TmpSecretId\":\"ak-" + call + "\""
                                            + ",\"TmpSecretKey\":\"sk-" + call + "\"}"
                                            + ",\"RequestId\":\"req-" + call + "\"}}";
                                }
                            };
                        }
                    };

            final Credential credential = provider.getCredentials();
            assertEquals(1, stsCallCount.get());

            // Enter the refresh reservation window: 3000 - 2500 = 500 <= 600
            nowSeconds.set(2500L);
            int threads = 8;
            final CountDownLatch start = new CountDownLatch(1);
            List<Future<String[]>> futures = new ArrayList<Future<String[]>>();
            for (int i = 0; i < threads; i++) {
                // Mix AbstractClient's getSnapshot() path with direct getters to cover both lock entry points.
                final boolean useSnapshot = i % 2 == 0;
                futures.add(executor.submit(new Callable<String[]>() {
                    @Override
                    public String[] call() throws Exception {
                        start.await();
                        Credential source = useSnapshot ? credential.getSnapshot() : credential;
                        return new String[] {source.getSecretId(), source.getSecretKey(),
                                source.getToken()};
                    }
                }));
            }
            start.countDown();
            for (Future<String[]> future : futures) {
                String[] observed = future.get(10, TimeUnit.SECONDS);
                assertEquals("ak-2", observed[0]);
                assertEquals("sk-2", observed[1]);
                assertEquals("sts-token-2", observed[2]);
            }
            assertEquals(2, stsCallCount.get());
        } finally {
            executor.shutdownNow();
            Files.deleteIfExists(tokenFile);
        }
    }

    @Test
    public void testConfigurableOidcRoleArnProvider_getterRefreshAndSnapshotDoNotDeadlock() throws Exception {
        Path tokenFile = Files.createTempFile("oidc-token-lock-order-", ".jwt");
        try {
            Files.write(tokenFile, "jwt-token".getBytes(StandardCharsets.UTF_8));
            Map<String, String> env = new HashMap<String, String>();
            env.put("TKE_REGION", "ap-guangzhou");
            env.put("TKE_PROVIDER_ID", "prvd-123");
            env.put("TKE_ROLE_ARN", "qcs::cam::uin/10001:roleName/tke-role");
            env.put("TKE_WEB_IDENTITY_TOKEN_FILE", tokenFile.toString());

            final AtomicLong nowSeconds = new AtomicLong(1000L);
            final AtomicInteger stsCallCount = new AtomicInteger(0);
            final CountDownLatch refreshInSts = new CountDownLatch(1);
            final CountDownLatch releaseSts = new CountDownLatch(1);

            SsmRequester.ConfigurableOidcRoleArnProvider provider =
                    new SsmRequester.ConfigurableOidcRoleArnProvider("sts.internal.tencentcloudapi.com", env) {
                        @Override
                        long currentTimeSeconds() {
                            return nowSeconds.get();
                        }

                        @Override
                        CommonClient createStsClient(String region, ClientProfile clientProfile) {
                            return new CommonClient("sts", "2018-08-13", new Credential("", ""), region, clientProfile) {
                                @Override
                                public String commonRequest(AbstractModel req, String actionName) {
                                    int call = stsCallCount.incrementAndGet();
                                    if (call == 2) {
                                        refreshInSts.countDown();
                                        try {
                                            releaseSts.await(5, TimeUnit.SECONDS);
                                        } catch (InterruptedException e) {
                                            Thread.currentThread().interrupt();
                                        }
                                    }
                                    return "{\"Response\":{\"ExpiredTime\":" + (2000L + call * 1000L)
                                            + ",\"Credentials\":{\"Token\":\"sts-token-" + call + "\""
                                            + ",\"TmpSecretId\":\"ak-" + call + "\""
                                            + ",\"TmpSecretKey\":\"sk-" + call + "\"}"
                                            + ",\"RequestId\":\"req-" + call + "\"}}";
                                }
                            };
                        }
                    };

            final Credential credential = provider.getCredentials();
            nowSeconds.set(2500L);

            final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
            final AtomicReference<Credential> snapshot = new AtomicReference<Credential>();
            // Direct getter starts the refresh and parks inside STS.
            Thread getterThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        credential.getSecretId();
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    }
                }
            });
            getterThread.setDaemon(true);
            getterThread.start();
            assertTrue(refreshInSts.await(5, TimeUnit.SECONDS));

            // getSnapshot() (AbstractClient's read path) arrives while the refresh is in flight.
            Thread snapshotThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        snapshot.set(credential.getSnapshot());
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    }
                }
            });
            snapshotThread.setDaemon(true);
            snapshotThread.start();
            long deadline = System.currentTimeMillis() + 5000L;
            while (snapshotThread.getState() != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) {
                Thread.sleep(5L);
            }
            assertEquals(Thread.State.BLOCKED, snapshotThread.getState());

            releaseSts.countDown();
            getterThread.join(5000L);
            snapshotThread.join(5000L);
            assertFalse("getter refresh deadlocked", getterThread.isAlive());
            assertFalse("snapshot read deadlocked", snapshotThread.isAlive());
            assertNull(failure.get());
            assertEquals("ak-2", snapshot.get().getSecretId());
            assertEquals("sk-2", snapshot.get().getSecretKey());
            assertEquals("sts-token-2", snapshot.get().getToken());
            assertEquals(2, stsCallCount.get());
        } finally {
            Files.deleteIfExists(tokenFile);
        }
    }

    @Test
    public void testConfigurableOidcRoleArnProvider_missingTokenFileAndStsErrorDoNotLeakToken() throws Exception {
        Map<String, String> env = new HashMap<String, String>();
        env.put("TKE_REGION", "ap-guangzhou");
        env.put("TKE_PROVIDER_ID", "prvd-123");
        env.put("TKE_ROLE_ARN", "qcs::cam::uin/10001:roleName/tke-role");
        env.put("TKE_WEB_IDENTITY_TOKEN_FILE", "/nonexistent/oidc/token-file");

        try {
            new SsmRequester.ConfigurableOidcRoleArnProvider("sts.internal.tencentcloudapi.com", env);
            fail("Expected TencentCloudSDKException for missing token file");
        } catch (TencentCloudSDKException e) {
            assertTrue(e.getMessage().contains("failed to read token file"));
        }

        Path tokenFile = Files.createTempFile("oidc-token-err-", ".txt");
        try {
            String sensitiveJwt = "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.sensitive-payload";
            Files.write(tokenFile, sensitiveJwt.getBytes(StandardCharsets.UTF_8));
            env.put("TKE_WEB_IDENTITY_TOKEN_FILE", tokenFile.toString());

            SsmRequester.ConfigurableOidcRoleArnProvider provider =
                    new SsmRequester.ConfigurableOidcRoleArnProvider("sts.internal.tencentcloudapi.com", env) {
                        @Override
                        CommonClient createStsClient(String region, ClientProfile clientProfile) {
                            return new CommonClient("sts", "2018-08-13", new Credential("", ""), region, clientProfile) {
                                @Override
                                public String commonRequest(AbstractModel req, String actionName)
                                        throws TencentCloudSDKException {
                                    throw new TencentCloudSDKException("STS internal endpoint timeout");
                                }
                            };
                        }
                    };
            try {
                provider.getCredentials();
                fail("Expected TencentCloudSDKException when STS fails");
            } catch (TencentCloudSDKException e) {
                assertFalse(e.getMessage().contains(sensitiveJwt));
            }
        } finally {
            Files.deleteIfExists(tokenFile);
        }
    }

    @Test
    public void testCreateOidcCredential_wrapsRootCauseMessage() throws Exception {
        org.junit.Assume.assumeTrue("requires TKE_REGION to be absent", System.getenv("TKE_REGION") == null);
        SsmAccount account = SsmAccount.withOidc("ap-guangzhou")
                .withStsEndpoint("sts.internal.tencentcloudapi.com");
        Method method = SsmRequester.class.getDeclaredMethod("createOidcCredential", SsmAccount.class);
        method.setAccessible(true);
        try {
            method.invoke(null, account);
            fail("Expected SsmRotationException when TKE OIDC env is missing");
        } catch (InvocationTargetException e) {
            assertTrue(e.getCause() instanceof SsmRotationException);
            String message = e.getCause().getMessage();
            assertTrue(message, message.startsWith("Failed to obtain OIDC role credentials: "));
            assertTrue(message, message.contains("TKE_REGION"));
        }
    }

    @Test
    public void testBuildClientFingerprint_permanentDifferentSecretKeySameLength_shouldDiffer() throws Exception {
        SsmAccount accountA = SsmAccount.withPermanentCredential("id", "abcd1234", "ap-guangzhou");
        SsmAccount accountB = SsmAccount.withPermanentCredential("id", "wxyz5678", "ap-guangzhou");

        String fingerprintA = invokeBuildClientFingerprint(accountA);
        String fingerprintB = invokeBuildClientFingerprint(accountB);

        assertNotEquals(fingerprintA, fingerprintB);
    }

    @Test
    public void testBuildClientFingerprint_temporaryDifferentToken_shouldDiffer() throws Exception {
        SsmAccount accountA = SsmAccount.withTemporaryCredential("id", "secret-key", "token-a", "ap-guangzhou");
        SsmAccount accountB = SsmAccount.withTemporaryCredential("id", "secret-key", "token-b", "ap-guangzhou");

        String fingerprintA = invokeBuildClientFingerprint(accountA);
        String fingerprintB = invokeBuildClientFingerprint(accountB);

        assertNotEquals(fingerprintA, fingerprintB);
    }

    private static void setCachedClient(SsmRequester requester, SsmAccount account, SsmClient cachedClient)
            throws NoSuchFieldException, IllegalAccessException, NoSuchMethodException, InvocationTargetException {
        Field cachedClientField = SsmRequester.class.getDeclaredField("cachedClient");
        cachedClientField.setAccessible(true);
        cachedClientField.set(requester, cachedClient);

        Field fingerprintField = SsmRequester.class.getDeclaredField("cachedClientFingerprint");
        fingerprintField.setAccessible(true);
        fingerprintField.set(requester, invokeBuildClientFingerprint(account));
    }

    private static String invokeBuildClientFingerprint(SsmAccount account)
            throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        Method fingerprintMethod = SsmRequester.class.getDeclaredMethod("buildClientFingerprint", SsmAccount.class);
        fingerprintMethod.setAccessible(true);
        return (String) fingerprintMethod.invoke(null, account);
    }
}
