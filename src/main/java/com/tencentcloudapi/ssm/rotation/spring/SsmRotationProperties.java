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

package com.tencentcloudapi.ssm.rotation.spring;

import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationPoolType;
import com.tencentcloudapi.ssm.rotation.ssm.CredentialType;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Spring Boot 自动装配配置模型。
 *
 * <p>属性前缀为 {@code ssm.rotation}. 未配置数据库类型时保持 SDK 1.0.x
 * 的 MySQL 行为。</p>
 */
@Data
@ConfigurationProperties(prefix = "ssm.rotation")
public class SsmRotationProperties {

    /**
     * 是否启用自动装配。默认关闭，避免意外接管。
     */
    private boolean enabled = false;

    /**
     * single: 单数据源，multi: 多数据源。
     */
    private Mode mode = Mode.SINGLE;

    /**
     * 是否允许覆盖同名 Bean。
     *
     * @deprecated 未接入自动装配，配置后不生效；保留仅为兼容已有配置文件。
     */
    @Deprecated
    private boolean allowOverride = false;

    /**
     * 全局轮询间隔（毫秒），可被数据源级别覆盖。
     */
    private long watchIntervalMs = 10000L;

    /**
     * 全局上一连接代排空超时（毫秒），可被数据源级配置覆盖。
     */
    private long drainTimeoutMs = 30000L;

    /**
     * 全局候选连接校验超时（秒），可被数据源级配置覆盖。
     */
    private int validationTimeoutSeconds = 5;

    /**
     * 全局认证配置。
     */
    private CredentialProperties credential = new CredentialProperties();

    /**
     * 单数据源最简写法的快捷字段。
     */
    private String secretName;
    private SsmRotationPoolType poolType = SsmRotationPoolType.DRUID;
    private DbProperties db = new DbProperties();

    /**
     * 单数据源显式配置块。
     */
    private DataSourceProperties datasource;

    /**
     * 多数据源配置块。
     */
    private Map<String, DataSourceProperties> datasources = new LinkedHashMap<>();

    public DataSourceProperties resolveSingleDataSource() {
        DataSourceProperties resolved;
        if (datasource == null) {
            resolved = new DataSourceProperties();
            resolved.setDb(db == null ? new DbProperties() : db.copy());
        } else {
            resolved = datasource.copy();
        }

        if (isBlank(resolved.getSecretName())) {
            resolved.setSecretName(secretName);
        }
        if (resolved.getPoolType() == null) {
            resolved.setPoolType(poolType);
        }
        if (resolved.getDb() == null) {
            resolved.setDb(new DbProperties());
        }
        if (datasource != null) {
            resolved.getDb().mergeMissing(db);
        }
        if (resolved.getWatchIntervalMs() == null) {
            resolved.setWatchIntervalMs(watchIntervalMs);
        }
        if (resolved.getDrainTimeoutMs() == null) {
            resolved.setDrainTimeoutMs(drainTimeoutMs);
        }
        if (resolved.getValidationTimeoutSeconds() == null) {
            resolved.setValidationTimeoutSeconds(validationTimeoutSeconds);
        }
        if (isBlank(resolved.getBeanName())) {
            resolved.setBeanName("dataSource");
        }
        resolved.setPrimary(true);
        return resolved;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public enum Mode {
        SINGLE,
        MULTI
    }

    @Data
    public static class CredentialProperties {
        /** SSM 认证方式：PERMANENT、TEMPORARY、CAM_ROLE 或 OIDC。 */
        private CredentialType type = CredentialType.PERMANENT;
        /** 腾讯云地域，例如 ap-guangzhou。 */
        private String region;
        /** 固定或临时凭据 SecretId。 */
        @lombok.ToString.Exclude
        private String secretId;
        /** 固定或临时凭据 SecretKey。 */
        @lombok.ToString.Exclude
        private String secretKey;
        /** 临时凭据 Token。 */
        @lombok.ToString.Exclude
        private String token;
        /** CVM CAM 角色名称。 */
        private String roleName;
        /** 可选的自定义 SSM 接入点。 */
        private String endpoint;
        /** 可选的自定义 STS 接入点（用于 OIDC 认证获取临时凭据，例如 sts.internal.tencentcloudapi.com）。 */
        private String stsEndpoint;
    }

    @Data
    public static class DataSourceProperties {
        /**
         * 数据源 Bean 名称。
         *
         * @deprecated 未接入自动装配（Bean 名固定为 dataSource，多数据源通过 ssmRotationDataSources 获取），
         * 配置后不生效；保留仅为兼容已有配置文件。
         */
        @Deprecated
        private String beanName;
        /** 多数据源模式下是否为主数据源。 */
        private Boolean primary;
        /** 连接池类型：HIKARI、DRUID 或 DBCP。 */
        private SsmRotationPoolType poolType;
        /** 当前数据源的 SSM 轮询间隔（毫秒）。 */
        private Long watchIntervalMs;
        /** 兼容字段：上一连接代排空超时（毫秒）。 */
        private Long drainTimeoutMs;
        /** 兼容字段：候选连接校验超时（秒）。 */
        private Integer validationTimeoutSeconds;
        /** 推荐的候选验证与排空策略配置。 */
        private RotationProperties rotation = new RotationProperties();
        /** SSM 数据库凭据名称。 */
        private String secretName;
        /** 数据库连接配置。 */
        private DbProperties db = new DbProperties();

        private DruidProperties druid = new DruidProperties();
        private HikariProperties hikari = new HikariProperties();
        private DbcpProperties dbcp = new DbcpProperties();

        public DataSourceProperties copy() {
            DataSourceProperties copy = new DataSourceProperties();
            copy.beanName = this.beanName;
            copy.primary = this.primary;
            copy.poolType = this.poolType;
            copy.watchIntervalMs = this.watchIntervalMs;
            copy.drainTimeoutMs = this.drainTimeoutMs;
            copy.validationTimeoutSeconds = this.validationTimeoutSeconds;
            copy.rotation = this.rotation == null ? null : this.rotation.copy();
            copy.secretName = this.secretName;
            copy.db = this.db == null ? null : this.db.copy();
            copy.druid = this.druid == null ? null : this.druid.copy();
            copy.hikari = this.hikari == null ? null : this.hikari.copy();
            copy.dbcp = this.dbcp == null ? null : this.dbcp.copy();
            return copy;
        }
    }

    @Data
    public static class RotationProperties {
        /** 候选连接代校验超时（毫秒）。 */
        private Long validationTimeoutMs;
        /** 上一连接代排空超时（毫秒）。 */
        private Long drainTimeoutMs;

        public RotationProperties copy() {
            RotationProperties copy = new RotationProperties();
            copy.validationTimeoutMs = this.validationTimeoutMs;
            copy.drainTimeoutMs = this.drainTimeoutMs;
            return copy;
        }
    }

    @Data
    public static class DbProperties {
        /** 数据库主机名、IPv4 或 IPv6 地址。 */
        private String ip;
        /** 数据库端口；未显式配置时使用对应方言默认端口。 */
        private Integer port = 3306;
        @lombok.Getter(lombok.AccessLevel.PACKAGE)
        @lombok.Setter(lombok.AccessLevel.NONE)
        @lombok.EqualsAndHashCode.Exclude
        @lombok.ToString.Exclude
        private boolean portExplicitlySet;
        /** 数据库名或 catalog 名称。 */
        private String name;
        /** @deprecated use {@link #jdbcProperties}. */
        @Deprecated
        private String paramStr;
        /** 数据库方言标识；默认 mysql，也可使用 ServiceLoader 扩展标识。 */
        private String type;
        /** 结构化 JDBC 驱动属性；禁止覆盖账号、密码、主机、端口和数据库名。 */
        private Map<String, String> jdbcProperties = new LinkedHashMap<>();
        /** JDBC 驱动连接超时（秒）；未配置时继承根级 ssm.rotation.db，仍未配置则为 5。 */
        private Integer connectTimeoutSeconds;
        /** JDBC 驱动 socket 超时（秒）；未配置时继承根级 ssm.rotation.db，仍未配置则为 5。 */
        private Integer socketTimeoutSeconds;

        public void mergeMissing(DbProperties source) {
            if (source == null) {
                return;
            }
            if (isBlank(ip)) {
                ip = source.ip;
            }
            if (!portExplicitlySet && source.portExplicitlySet) {
                port = source.port;
                portExplicitlySet = true;
            }
            if (isBlank(name)) {
                name = source.name;
            }
            if (isBlank(paramStr)) {
                paramStr = source.paramStr;
            }
            if (isBlank(type)) {
                type = source.type;
            }
            if ((jdbcProperties == null || jdbcProperties.isEmpty())
                    && source.jdbcProperties != null) {
                jdbcProperties = new LinkedHashMap<>(source.jdbcProperties);
            }
            if (connectTimeoutSeconds == null) {
                connectTimeoutSeconds = source.connectTimeoutSeconds;
            }
            if (socketTimeoutSeconds == null) {
                socketTimeoutSeconds = source.socketTimeoutSeconds;
            }
        }

        public DbProperties copy() {
            DbProperties copy = new DbProperties();
            copy.ip = this.ip;
            copy.port = this.port;
            copy.portExplicitlySet = this.portExplicitlySet;
            copy.name = this.name;
            copy.paramStr = this.paramStr;
            copy.type = this.type;
            copy.jdbcProperties = this.jdbcProperties == null
                    ? new LinkedHashMap<>() : new LinkedHashMap<>(this.jdbcProperties);
            copy.connectTimeoutSeconds = this.connectTimeoutSeconds;
            copy.socketTimeoutSeconds = this.socketTimeoutSeconds;
            return copy;
        }

        public void setPort(Integer port) {
            this.port = port;
            this.portExplicitlySet = true;
        }
    }

    @Data
    public static class DruidProperties {
        private Integer maxActive = 20;
        private Integer minIdle = 5;
        private Integer initialSize = 5;
        private Long maxWait = 60000L;
        private Long timeBetweenEvictionRunsMillis = 60000L;
        private Long minEvictableIdleTimeMillis = 300000L;
        /** 校验 SQL；未配置时使用数据库方言默认值。 */
        private String validationQuery;
        private Boolean testWhileIdle = true;
        private Boolean testOnBorrow = false;
        private Boolean testOnReturn = false;
        private Boolean keepAlive = true;
        private Long keepAliveBetweenTimeMillis = 120000L;

        /**
         * 扩展属性（内部使用）：收集所有 SDK 未显式暴露的 Druid 原生参数。
         * <p>用户无需使用 extra-properties 层级，直接在 druid 下平级配置即可，例如：</p>
         * <pre>
         * ssm.rotation.datasource.druid.max-evictable-idle-time-millis=900000
         * ssm.rotation.datasource.druid.phy-timeout-millis=0
         * </pre>
         * <p>SDK 会自动将未识别的属性收集到此 Map 中，通过公开 JavaBean setter 设置到原生连接池。</p>
         * <p>同时也兼容显式的 extra-properties 写法（向后兼容）。</p>
         */
        private java.util.Map<String, Object> extraProperties = new java.util.LinkedHashMap<>();

        /** SDK 已显式暴露的属性名集合，用于区分已知属性和扩展属性 */
        private static final java.util.Set<String> KNOWN_FIELDS = java.util.Collections.unmodifiableSet(
                new java.util.HashSet<>(java.util.Arrays.asList(
                        "maxActive", "minIdle", "initialSize", "maxWait",
                        "timeBetweenEvictionRunsMillis", "minEvictableIdleTimeMillis",
                        "validationQuery", "testWhileIdle", "testOnBorrow", "testOnReturn",
                        "keepAlive", "keepAliveBetweenTimeMillis", "extraProperties"
                )));

        public static java.util.Set<String> getKnownFields() {
            return KNOWN_FIELDS;
        }

        public DruidProperties copy() {
            DruidProperties copy = new DruidProperties();
            copy.maxActive = this.maxActive;
            copy.minIdle = this.minIdle;
            copy.initialSize = this.initialSize;
            copy.maxWait = this.maxWait;
            copy.timeBetweenEvictionRunsMillis = this.timeBetweenEvictionRunsMillis;
            copy.minEvictableIdleTimeMillis = this.minEvictableIdleTimeMillis;
            copy.validationQuery = this.validationQuery;
            copy.testWhileIdle = this.testWhileIdle;
            copy.testOnBorrow = this.testOnBorrow;
            copy.testOnReturn = this.testOnReturn;
            copy.keepAlive = this.keepAlive;
            copy.keepAliveBetweenTimeMillis = this.keepAliveBetweenTimeMillis;
            copy.extraProperties = this.extraProperties == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(this.extraProperties);
            return copy;
        }
    }

    @Data
    public static class HikariProperties {
        private Integer maximumPoolSize = 20;
        private Integer minimumIdle = 5;
        private Long connectionTimeout = 30000L;
        private Long idleTimeout = 600000L;
        private Long maxLifetime = 1800000L;
        /** 校验 SQL；未配置时使用数据库方言默认值。 */
        private String connectionTestQuery;
        private String poolName = "SSM-Rotation-HikariPool";

        /**
         * 扩展属性（内部使用）：收集所有 SDK 未显式暴露的 HikariCP 原生参数。
         * <p>用户无需使用 extra-properties 层级，直接在 hikari 下平级配置即可，例如：</p>
         * <pre>
         * ssm.rotation.datasource.hikari.leak-detection-threshold=60000
         * </pre>
         */
        private java.util.Map<String, Object> extraProperties = new java.util.LinkedHashMap<>();

        /** SDK 已显式暴露的属性名集合 */
        private static final java.util.Set<String> KNOWN_FIELDS = java.util.Collections.unmodifiableSet(
                new java.util.HashSet<>(java.util.Arrays.asList(
                        "maximumPoolSize", "minimumIdle", "connectionTimeout",
                        "idleTimeout", "maxLifetime", "connectionTestQuery", "poolName",
                        "extraProperties"
                )));

        public static java.util.Set<String> getKnownFields() {
            return KNOWN_FIELDS;
        }

        public HikariProperties copy() {
            HikariProperties copy = new HikariProperties();
            copy.maximumPoolSize = this.maximumPoolSize;
            copy.minimumIdle = this.minimumIdle;
            copy.connectionTimeout = this.connectionTimeout;
            copy.idleTimeout = this.idleTimeout;
            copy.maxLifetime = this.maxLifetime;
            copy.connectionTestQuery = this.connectionTestQuery;
            copy.poolName = this.poolName;
            copy.extraProperties = this.extraProperties == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(this.extraProperties);
            return copy;
        }
    }

    @Data
    public static class DbcpProperties {
        private Integer maxTotal = 20;
        private Integer minIdle = 5;
        private Integer maxIdle = 10;
        private Integer initialSize = 5;
        private Long maxWaitMillis = 60000L;
        private Long timeBetweenEvictionRunsMillis = 60000L;
        private Long minEvictableIdleTimeMillis = 300000L;
        private Long softMinEvictableIdleTimeMillis = 120000L;
        /** 校验 SQL；未配置时使用数据库方言默认值。 */
        private String validationQuery;
        private Boolean testWhileIdle = true;
        private Boolean testOnBorrow = true;
        private Boolean testOnReturn = false;

        /**
         * 扩展属性（内部使用）：收集所有 SDK 未显式暴露的 DBCP 原生参数。
         * <p>用户无需使用 extra-properties 层级，直接在 dbcp 下平级配置即可，例如：</p>
         * <pre>
         * ssm.rotation.datasource.dbcp.num-tests-per-eviction-run=3
         * ssm.rotation.datasource.dbcp.log-abandoned=true
         * </pre>
         */
        private java.util.Map<String, Object> extraProperties = new java.util.LinkedHashMap<>();

        /** SDK 已显式暴露的属性名集合 */
        private static final java.util.Set<String> KNOWN_FIELDS = java.util.Collections.unmodifiableSet(
                new java.util.HashSet<>(java.util.Arrays.asList(
                        "maxTotal", "minIdle", "maxIdle", "initialSize",
                        "maxWaitMillis", "timeBetweenEvictionRunsMillis",
                        "minEvictableIdleTimeMillis", "softMinEvictableIdleTimeMillis",
                        "validationQuery", "testWhileIdle", "testOnBorrow", "testOnReturn",
                        "extraProperties"
                )));

        public static java.util.Set<String> getKnownFields() {
            return KNOWN_FIELDS;
        }

        public DbcpProperties copy() {
            DbcpProperties copy = new DbcpProperties();
            copy.maxTotal = this.maxTotal;
            copy.minIdle = this.minIdle;
            copy.maxIdle = this.maxIdle;
            copy.initialSize = this.initialSize;
            copy.maxWaitMillis = this.maxWaitMillis;
            copy.timeBetweenEvictionRunsMillis = this.timeBetweenEvictionRunsMillis;
            copy.minEvictableIdleTimeMillis = this.minEvictableIdleTimeMillis;
            copy.softMinEvictableIdleTimeMillis = this.softMinEvictableIdleTimeMillis;
            copy.validationQuery = this.validationQuery;
            copy.testWhileIdle = this.testWhileIdle;
            copy.testOnBorrow = this.testOnBorrow;
            copy.testOnReturn = this.testOnReturn;
            copy.extraProperties = this.extraProperties == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(this.extraProperties);
            return copy;
        }
    }
}
