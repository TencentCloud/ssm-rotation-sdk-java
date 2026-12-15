/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.tencentcloudapi.ssm.rotation.quickstart;

import com.tencentcloudapi.ssm.rotation.ssm.CredentialType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * QuickStart / Auto-Configuration 共享的数据源配置模型
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SsmRotationDataSourceOptions {

    @Builder.Default
    private SsmRotationPoolType poolType = SsmRotationPoolType.DRUID;

    @Builder.Default
    private long watchIntervalMs = 10000L;

    @Builder.Default
    private CredentialType credentialType = CredentialType.PERMANENT;

    private String region;
    private String secretId;
    private String secretKey;
    private String token;
    private String roleName;
    private String endpoint;
    private String stsEndpoint;

    private String secretName;
    private String ipAddress;

    /**
     * Database port. Defaults to 3306 for 1.x compatibility; QuickStart and Spring auto-configuration
     * replace it with the selected dialect's default port when no port is configured.
     */
    @Builder.Default
    private int port = 3306;

    private String dbName;

    /** @deprecated use {@link #jdbcProperties} for new integrations. */
    @Deprecated
    private String paramStr;

    @Builder.Default
    private int connectTimeoutSeconds = 5;

    @Builder.Default
    private int socketTimeoutSeconds = 5;

    @Builder.Default
    private DruidOptions druid = DruidOptions.builder().build();

    @Builder.Default
    private HikariOptions hikari = HikariOptions.builder().build();

    @Builder.Default
    private DbcpOptions dbcp = DbcpOptions.builder().build();

    @Builder.Default
    private String databaseType = "mysql";

    @Builder.Default
    private Map<String, String> jdbcProperties = new LinkedHashMap<>();

    @Builder.Default
    private long drainTimeoutMs = 30000L;

    @Builder.Default
    private int validationTimeoutSeconds = 5;

    /** Preserves the public 1.0.2 all-arguments constructor descriptor. */
    public SsmRotationDataSourceOptions(SsmRotationPoolType poolType, long watchIntervalMs,
                                        CredentialType credentialType, String region,
                                        String secretId, String secretKey, String token,
                                        String roleName, String endpoint, String secretName,
                                        String ipAddress, int port, String dbName, String paramStr,
                                        int connectTimeoutSeconds, int socketTimeoutSeconds,
                                        DruidOptions druid, HikariOptions hikari, DbcpOptions dbcp) {
        this(poolType, watchIntervalMs, credentialType, region, secretId, secretKey, token,
                roleName, endpoint, null, secretName, ipAddress, port, dbName, paramStr,
                connectTimeoutSeconds, socketTimeoutSeconds, druid, hikari, dbcp,
                "mysql", new LinkedHashMap<String, String>(), 30000L, 5);
    }

    /** Preserves the public 1.1.0 all-arguments constructor descriptor. */
    public SsmRotationDataSourceOptions(SsmRotationPoolType poolType, long watchIntervalMs,
                                        CredentialType credentialType, String region,
                                        String secretId, String secretKey, String token,
                                        String roleName, String endpoint, String secretName,
                                        String ipAddress, int port, String dbName, String paramStr,
                                        int connectTimeoutSeconds, int socketTimeoutSeconds,
                                        DruidOptions druid, HikariOptions hikari, DbcpOptions dbcp,
                                        String databaseType, Map<String, String> jdbcProperties,
                                        long drainTimeoutMs, int validationTimeoutSeconds) {
        this(poolType, watchIntervalMs, credentialType, region, secretId, secretKey, token,
                roleName, endpoint, null, secretName, ipAddress, port, dbName, paramStr,
                connectTimeoutSeconds, socketTimeoutSeconds, druid, hikari, dbcp,
                databaseType, jdbcProperties, drainTimeoutMs, validationTimeoutSeconds);
    }

    @Getter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DruidOptions {
        @Builder.Default
        private int maxActive = 20;
        @Builder.Default
        private int minIdle = 5;
        @Builder.Default
        private int initialSize = 5;
        @Builder.Default
        private long maxWait = 60000L;
        @Builder.Default
        private long timeBetweenEvictionRunsMillis = 60000L;
        @Builder.Default
        private long minEvictableIdleTimeMillis = 300000L;
        /** Validation SQL; {@code null} uses the database dialect default. */
        private String validationQuery;
        @Builder.Default
        private boolean testWhileIdle = true;
        @Builder.Default
        private boolean testOnBorrow = false;
        @Builder.Default
        private boolean testOnReturn = false;
        @Builder.Default
        private boolean keepAlive = true;
        @Builder.Default
        private long keepAliveBetweenTimeMillis = 120000L;

        /**
         * 扩展属性：用于设置 SDK 未显式暴露的 Druid 原生参数。
         * <p>key 为 Druid setter 方法名去掉 "set" 前缀后首字母小写的属性名，
         * 例如 "maxEvictableIdleTimeMillis"、"phyTimeoutMillis" 等。</p>
         * <p>extraProperties 在显式参数（如 maxActive、minIdle 等）之后应用，同名配置以 extraProperties 为准。</p>
         */
        @Builder.Default
        private java.util.Map<String, Object> extraProperties = new java.util.LinkedHashMap<>();
    }

    @Getter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HikariOptions {
        @Builder.Default
        private int maximumPoolSize = 20;
        @Builder.Default
        private int minimumIdle = 5;
        @Builder.Default
        private long connectionTimeout = 30000L;
        @Builder.Default
        private long idleTimeout = 600000L;
        @Builder.Default
        private long maxLifetime = 1800000L;
        /** Validation SQL; {@code null} uses the database dialect default. */
        private String connectionTestQuery;
        @Builder.Default
        private String poolName = "SSM-Rotation-HikariPool";

        /**
         * 扩展属性：用于设置 SDK 未显式暴露的 HikariCP 原生参数。
         * <p>key 为 HikariConfig 的属性名，例如 "leakDetectionThreshold"、"registerMbeans" 等。</p>
         */
        @Builder.Default
        private java.util.Map<String, Object> extraProperties = new java.util.LinkedHashMap<>();
    }

    @Getter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DbcpOptions {
        @Builder.Default
        private int maxTotal = 20;
        @Builder.Default
        private int minIdle = 5;
        @Builder.Default
        private int maxIdle = 10;
        @Builder.Default
        private int initialSize = 5;
        @Builder.Default
        private long maxWaitMillis = 60000L;
        @Builder.Default
        private long timeBetweenEvictionRunsMillis = 60000L;
        @Builder.Default
        private long minEvictableIdleTimeMillis = 300000L;
        @Builder.Default
        private long softMinEvictableIdleTimeMillis = 120000L;
        /** Validation SQL; {@code null} uses the database dialect default. */
        private String validationQuery;
        @Builder.Default
        private boolean testWhileIdle = true;
        @Builder.Default
        private boolean testOnBorrow = true;
        @Builder.Default
        private boolean testOnReturn = false;

        /**
         * 扩展属性：用于设置 SDK 未显式暴露的 DBCP 原生参数。
         * <p>key 为 BasicDataSource 的属性名，例如 "numTestsPerEvictionRun"、"logAbandoned" 等。</p>
         */
        @Builder.Default
        private java.util.Map<String, Object> extraProperties = new java.util.LinkedHashMap<>();
    }
}
