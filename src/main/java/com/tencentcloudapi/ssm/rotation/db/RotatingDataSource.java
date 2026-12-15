/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

package com.tencentcloudapi.ssm.rotation.db;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.config.DatabaseConnectionConfig;
import com.tencentcloudapi.ssm.rotation.config.PoolConfig;
import com.tencentcloudapi.ssm.rotation.config.RotationPolicy;
import com.tencentcloudapi.ssm.rotation.dialect.DatabaseDialect;
import com.tencentcloudapi.ssm.rotation.dialect.DatabaseDialectRegistry;
import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationDataSourceFactory;
import com.tencentcloudapi.ssm.rotation.quickstart.SsmRotationDataSourceOptions;
import com.tencentcloudapi.ssm.rotation.ssm.CredentialType;
import com.tencentcloudapi.ssm.rotation.ssm.SsmAccount;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;

/**
 * Recommended database-neutral {@link DataSource} facade.
 *
 * <p>The data source reads only the SSM current version. When that version changes,
 * it creates and validates a candidate native pool, atomically publishes it, and
 * drains the previous pool generation. Callers should obtain a connection for each
 * unit of work and close it normally.</p>
 *
 * <p>Use {@link #builder()} to create an instance and call {@link #close()} during
 * application shutdown.</p>
 *
 * @since 1.1.0
 */
public final class RotatingDataSource implements DataSource, AutoCloseable {

    private final DataSource delegate;
    private final AbstractSsmRotationDataSource<?> managedDelegate;

    private RotatingDataSource(DataSource delegate) {
        this.delegate = delegate;
        this.managedDelegate = (AbstractSsmRotationDataSource<?>) delegate;
    }

    /** @return a new recommended data-source builder */
    public static Builder builder() { return new Builder(); }

    /**
     * Registers a listener that receives sanitized successful-rotation events.
     *
     * @param listener listener to register
     */
    public void addRotationListener(RotationListener listener) {
        managedDelegate.getRotationDb().addRotationListener(listener);
    }

    /**
     * Removes a previously registered listener.
     *
     * @param listener listener to remove
     * @return whether the listener was registered
     */
    public boolean removeRotationListener(RotationListener listener) {
        return managedDelegate.getRotationDb().removeRotationListener(listener);
    }

    /** @return whether SSM polling and the active connection generation are healthy */
    public boolean isHealthy() { return managedDelegate.isHealthy(); }

    /** @return detailed SDK health information without a password or secret payload */
    public DynamicSecretRotationDb.HealthCheckResult getHealthCheckResult() {
        return managedDelegate.getHealthCheckResult();
    }

    @Override
    public Connection getConnection() throws SQLException { return delegate.getConnection(); }

    /**
     * Caller-supplied database credentials are intentionally unsupported because they
     * bypass SSM generation guarantees.
     *
     * @throws SQLFeatureNotSupportedException always
     */
    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        throw new SQLFeatureNotSupportedException(
                "Caller-supplied database credentials bypass SSM rotation and are not supported");
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException { return delegate.getLogWriter(); }
    @Override
    public void setLogWriter(PrintWriter out) throws SQLException { delegate.setLogWriter(out); }
    @Override
    public void setLoginTimeout(int seconds) throws SQLException { delegate.setLoginTimeout(seconds); }
    @Override
    public int getLoginTimeout() throws SQLException { return delegate.getLoginTimeout(); }
    @Override
    public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return delegate.getParentLogger();
    }
    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) { return iface.cast(this); }
        return delegate.unwrap(iface);
    }
    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || delegate.isWrapperFor(iface);
    }
    @Override
    public void close() { managedDelegate.close(); }

    /** Builder for {@link RotatingDataSource}. */
    public static final class Builder {
        private SsmAccount ssmAccount;
        private String secretName;
        private DatabaseConnectionConfig database;
        private PoolConfig pool = PoolConfig.hikari().build();
        private RotationPolicy rotation = RotationPolicy.builder().build();

        /** Sets the SSM service authentication configuration. */
        public Builder ssmAccount(SsmAccount value) { this.ssmAccount = value; return this; }
        /** Sets the SSM database secret name. */
        public Builder secretName(String value) { this.secretName = value; return this; }
        /** Sets the database-vendor-neutral connection configuration. */
        public Builder database(DatabaseConnectionConfig value) { this.database = value; return this; }
        /** Sets the native pool template; defaults to HikariCP. */
        public Builder pool(PoolConfig value) { this.pool = value; return this; }
        /** Sets polling, validation, and draining policy. */
        public Builder rotation(RotationPolicy value) { this.rotation = value; return this; }

        /**
         * Creates and initializes the rotating data source.
         *
         * @return initialized data source
         * @throws SsmRotationException when configuration, SSM access, driver loading,
         *                              or initial pool validation fails
         */
        public RotatingDataSource build() throws SsmRotationException {
            if (ssmAccount == null || database == null || secretName == null || secretName.trim().isEmpty()) {
                throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                        "ssmAccount, secretName and database are required");
            }
            DatabaseDialect dialect = new DatabaseDialectRegistry().require(database.getDatabaseType());
            int port = database.getPort() == null ? dialect.defaultPort() : database.getPort();
            RotationPolicy effectiveRotation = rotation == null ? RotationPolicy.builder().build() : rotation;
            PoolConfig effectivePool = pool == null ? PoolConfig.hikari().build() : pool;
            long validationTimeoutMs = effectiveRotation.getValidationTimeoutMs();
            if (validationTimeoutMs <= 0 || validationTimeoutMs > 300000L) {
                throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                        "validationTimeoutMs must be between 1 and 300000");
            }

            SsmRotationDataSourceOptions options = SsmRotationDataSourceOptions.builder()
                    .poolType(effectivePool.getType())
                    .watchIntervalMs(effectiveRotation.getWatchIntervalMs())
                    .credentialType(ssmAccount.getCredentialType() == null
                            ? CredentialType.PERMANENT : ssmAccount.getCredentialType())
                    .region(ssmAccount.getRegion())
                    .secretId(ssmAccount.getSecretId())
                    .secretKey(ssmAccount.getSecretKey())
                    .token(ssmAccount.getToken())
                    .roleName(ssmAccount.getRoleName())
                    .endpoint(ssmAccount.getEndpoint())
                    .stsEndpoint(ssmAccount.getStsEndpoint())
                    .secretName(secretName)
                    .databaseType(database.getDatabaseType())
                    .ipAddress(database.getHost())
                    .port(port)
                    .dbName(database.getDatabaseName())
                    .paramStr(database.getLegacyParamStr())
                    .connectTimeoutSeconds(database.getConnectTimeoutSeconds())
                    .socketTimeoutSeconds(database.getSocketTimeoutSeconds())
                    .jdbcProperties(database.getJdbcProperties())
                    .drainTimeoutMs(effectiveRotation.getDrainTimeoutMs())
                    .validationTimeoutSeconds((int) ((validationTimeoutMs + 999L) / 1000L))
                    .druid(effectivePool.getDruid())
                    .hikari(effectivePool.getHikari())
                    .dbcp(effectivePool.getDbcp())
                    .build();
            return new RotatingDataSource(SsmRotationDataSourceFactory.createDataSource(options));
        }
    }
}
