/* Copyright (c) 2017-2026 Tencent. All Rights Reserved. */
package com.tencentcloudapi.ssm.rotation.config;

import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationDataSourceOptions;
import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationPoolType;

/**
 * Typed pool selection for the recommended rotating data-source API.
 *
 * <p>Each account version creates an independent native pool from this immutable
 * template. Credentials are always supplied by the SDK and cannot be configured
 * through {@code extraProperties}.</p>
 *
 * @since 1.1.0
 */
public final class PoolConfig {

    private final SsmRotationPoolType type;
    private final SsmRotationDataSourceOptions.DruidOptions druid;
    private final SsmRotationDataSourceOptions.HikariOptions hikari;
    private final SsmRotationDataSourceOptions.DbcpOptions dbcp;

    private PoolConfig(SsmRotationPoolType type,
                       SsmRotationDataSourceOptions.DruidOptions druid,
                       SsmRotationDataSourceOptions.HikariOptions hikari,
                       SsmRotationDataSourceOptions.DbcpOptions dbcp) {
        this.type = type;
        this.druid = druid;
        this.hikari = hikari;
        this.dbcp = dbcp;
    }

    /** @return a HikariCP pool template builder */
    public static HikariBuilder hikari() { return new HikariBuilder(); }

    /** @return a Druid pool template builder */
    public static DruidBuilder druid() { return new DruidBuilder(); }

    /** @return an Apache DBCP2 pool template builder */
    public static DbcpBuilder dbcp() { return new DbcpBuilder(); }

    /** @return selected native pool type */
    public SsmRotationPoolType getType() { return type; }
    /** @return Druid options when selected, otherwise {@code null} */
    public SsmRotationDataSourceOptions.DruidOptions getDruid() { return druid; }
    /** @return HikariCP options when selected, otherwise {@code null} */
    public SsmRotationDataSourceOptions.HikariOptions getHikari() { return hikari; }
    /** @return DBCP2 options when selected, otherwise {@code null} */
    public SsmRotationDataSourceOptions.DbcpOptions getDbcp() { return dbcp; }

    /** Builds the HikariCP pool template used for every connection generation. */
    public static final class HikariBuilder {
        private final SsmRotationDataSourceOptions.HikariOptions.HikariOptionsBuilder delegate =
                SsmRotationDataSourceOptions.HikariOptions.builder();
        /** Sets the maximum pool size. */
        public HikariBuilder maximumPoolSize(int value) { delegate.maximumPoolSize(value); return this; }
        /** Sets the minimum idle connection count. */
        public HikariBuilder minimumIdle(int value) { delegate.minimumIdle(value); return this; }
        /** Sets the borrow timeout in milliseconds. */
        public HikariBuilder connectionTimeout(long value) { delegate.connectionTimeout(value); return this; }
        /** Sets the idle timeout in milliseconds. */
        public HikariBuilder idleTimeout(long value) { delegate.idleTimeout(value); return this; }
        /** Sets the maximum connection lifetime in milliseconds. */
        public HikariBuilder maxLifetime(long value) { delegate.maxLifetime(value); return this; }
        /** Overrides the dialect validation query. */
        public HikariBuilder validationQuery(String value) { delegate.connectionTestQuery(value); return this; }
        /** Sets the native pool name. */
        public HikariBuilder poolName(String value) { delegate.poolName(value); return this; }
        /** Applies additional non-credential HikariCP JavaBean properties. */
        public HikariBuilder extraProperties(java.util.Map<String, Object> value) {
            delegate.extraProperties(value); return this;
        }
        /** @return an immutable HikariCP pool template */
        public PoolConfig build() {
            return new PoolConfig(SsmRotationPoolType.HIKARI, null, delegate.build(), null);
        }
    }

    /** Builds the Druid pool template used for every connection generation. */
    public static final class DruidBuilder {
        private final SsmRotationDataSourceOptions.DruidOptions.DruidOptionsBuilder delegate =
                SsmRotationDataSourceOptions.DruidOptions.builder();
        /** Sets the maximum active connection count. */
        public DruidBuilder maxActive(int value) { delegate.maxActive(value); return this; }
        /** Sets the minimum idle connection count. */
        public DruidBuilder minIdle(int value) { delegate.minIdle(value); return this; }
        /** Sets the initial connection count. */
        public DruidBuilder initialSize(int value) { delegate.initialSize(value); return this; }
        /** Sets the borrow timeout in milliseconds. */
        public DruidBuilder maxWait(long value) { delegate.maxWait(value); return this; }
        /** Overrides the dialect validation query. */
        public DruidBuilder validationQuery(String value) { delegate.validationQuery(value); return this; }
        /** Applies additional non-credential Druid JavaBean properties. */
        public DruidBuilder extraProperties(java.util.Map<String, Object> value) {
            delegate.extraProperties(value); return this;
        }
        /** @return an immutable Druid pool template */
        public PoolConfig build() {
            return new PoolConfig(SsmRotationPoolType.DRUID, delegate.build(), null, null);
        }
    }

    /** Builds the Apache DBCP2 template used for every connection generation. */
    public static final class DbcpBuilder {
        private final SsmRotationDataSourceOptions.DbcpOptions.DbcpOptionsBuilder delegate =
                SsmRotationDataSourceOptions.DbcpOptions.builder();
        /** Sets the maximum total connection count. */
        public DbcpBuilder maxTotal(int value) { delegate.maxTotal(value); return this; }
        /** Sets the minimum idle connection count. */
        public DbcpBuilder minIdle(int value) { delegate.minIdle(value); return this; }
        /** Sets the maximum idle connection count. */
        public DbcpBuilder maxIdle(int value) { delegate.maxIdle(value); return this; }
        /** Sets the initial connection count. */
        public DbcpBuilder initialSize(int value) { delegate.initialSize(value); return this; }
        /** Sets the borrow timeout in milliseconds. */
        public DbcpBuilder maxWaitMillis(long value) { delegate.maxWaitMillis(value); return this; }
        /** Overrides the dialect validation query. */
        public DbcpBuilder validationQuery(String value) { delegate.validationQuery(value); return this; }
        /** Applies additional non-credential DBCP2 JavaBean properties. */
        public DbcpBuilder extraProperties(java.util.Map<String, Object> value) {
            delegate.extraProperties(value); return this;
        }
        /** @return an immutable DBCP2 pool template */
        public PoolConfig build() {
            return new PoolConfig(SsmRotationPoolType.DBCP, null, null, delegate.build());
        }
    }
}
