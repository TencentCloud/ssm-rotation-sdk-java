/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 */

package com.tencentcloudapi.ssm.rotation.dialect;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.config.DatabaseConnectionConfig;
import com.tencentcloudapi.ssm.rotation.ssm.DbAccount;

import java.sql.SQLException;
import java.util.Properties;
import java.util.Set;

/**
 * Database-specific JDBC behavior extension point.
 *
 * <p>Implementations are discovered with {@link java.util.ServiceLoader}. A dialect
 * is responsible only for database-vendor JDBC behavior; secret retrieval and pool
 * generation switching remain in the SDK core. Implementations must be stateless and
 * thread-safe because one instance can serve multiple data sources.</p>
 *
 * @since 1.1.0
 */
public interface DatabaseDialect {

    /**
     * Returns the canonical, lowercase database identifier used by configuration.
     *
     * @return a stable identifier such as {@code postgresql}
     */
    String id();

    /**
     * Returns additional lowercase identifiers accepted for this dialect.
     *
     * @return aliases, or an empty set when no aliases are supported
     */
    Set<String> aliases();

    /**
     * Returns the JDBC driver class that must be present in the application.
     *
     * @return fully qualified driver class name
     */
    String driverClassName();

    /**
     * Returns the port used when the application does not configure one.
     *
     * @return a valid TCP port
     */
    int defaultPort();

    /**
     * Builds a JDBC URL without embedding a username or password.
     *
     * @param config structured database configuration
     * @return JDBC URL for the target database
     * @throws SsmRotationException when the configuration is invalid for this dialect
     */
    String buildJdbcUrl(DatabaseConnectionConfig config) throws SsmRotationException;

    /**
     * Builds connection properties for one immutable account snapshot.
     * Implementations must reject user properties that attempt to override identity
     * fields such as username, password, host, port, or database name.
     *
     * @param config structured database configuration
     * @param account account from the current SSM version
     * @return a new properties object owned by the caller
     * @throws SsmRotationException when the properties are unsafe or invalid
     */
    Properties buildConnectionProperties(DatabaseConnectionConfig config, DbAccount account)
            throws SsmRotationException;

    /**
     * Returns a lightweight query used to validate a candidate connection generation.
     *
     * @return validation SQL
     */
    String defaultValidationQuery();

    /**
     * Determines whether a connection failure represents rejected database credentials.
     * Implementations should prefer SQLState and vendor codes and inspect chained
     * exceptions where necessary.
     *
     * @param exception JDBC failure
     * @return {@code true} only when refreshing the current SSM account can help
     */
    boolean isAuthenticationFailure(SQLException exception);
}
