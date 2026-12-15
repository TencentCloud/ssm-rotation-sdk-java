/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

package com.tencentcloudapi.ssm.rotation.dialect.builtin;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.config.DatabaseConnectionConfig;
import com.tencentcloudapi.ssm.rotation.dialect.AbstractDatabaseDialect;
import com.tencentcloudapi.ssm.rotation.dialect.DatabaseTypes;
import com.tencentcloudapi.ssm.rotation.ssm.DbAccount;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

/** PostgreSQL JDBC dialect. */
public final class PostgreSqlDialect extends AbstractDatabaseDialect {

    @Override
    public String id() { return DatabaseTypes.POSTGRESQL; }

    @Override
    public Set<String> aliases() {
        return new HashSet<String>(Arrays.asList("postgres", "pgsql", "pg"));
    }

    @Override
    public String driverClassName() { return "org.postgresql.Driver"; }

    @Override
    public int defaultPort() { return 5432; }

    @Override
    public String buildJdbcUrl(DatabaseConnectionConfig config) throws SsmRotationException {
        StringBuilder url = new StringBuilder("jdbc:postgresql://").append(endpoint(config));
        String databaseName = databaseName(config);
        if (databaseName != null) {
            url.append('/').append(databaseName);
        }
        return url.toString();
    }

    @Override
    public Properties buildConnectionProperties(DatabaseConnectionConfig config, DbAccount account)
            throws SsmRotationException {
        Properties properties = baseProperties(config, account);
        properties.setProperty("connectTimeout", String.valueOf(config.getConnectTimeoutSeconds()));
        properties.setProperty("socketTimeout", String.valueOf(config.getSocketTimeoutSeconds()));
        return properties;
    }

    @Override
    public String defaultValidationQuery() { return "SELECT 1"; }

    @Override
    public boolean isAuthenticationFailure(SQLException exception) {
        return matches(exception,
                new HashSet<String>(Arrays.asList("28P01", "28000")),
                Collections.<Integer>emptySet(),
                "password authentication failed");
    }
}
