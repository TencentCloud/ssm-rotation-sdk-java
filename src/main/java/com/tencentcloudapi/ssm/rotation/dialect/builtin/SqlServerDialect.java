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

/** Microsoft SQL Server JDBC dialect using SQL authentication. */
public final class SqlServerDialect extends AbstractDatabaseDialect {

    @Override
    public String id() { return DatabaseTypes.SQLSERVER; }

    @Override
    public Set<String> aliases() {
        return new HashSet<String>(Arrays.asList("mssql", "sql-server"));
    }

    @Override
    public String driverClassName() {
        return "com.microsoft.sqlserver.jdbc.SQLServerDriver";
    }

    @Override
    public int defaultPort() { return 1433; }

    @Override
    public String buildJdbcUrl(DatabaseConnectionConfig config) throws SsmRotationException {
        return "jdbc:sqlserver://" + endpoint(config);
    }

    @Override
    public Properties buildConnectionProperties(DatabaseConnectionConfig config, DbAccount account)
            throws SsmRotationException {
        Properties properties = baseProperties(config, account);
        if (databaseName(config) != null) {
            properties.setProperty("databaseName", databaseName(config));
        }
        if (!containsPropertyIgnoreCase(properties, "encrypt")) {
            properties.setProperty("encrypt", "true");
        }
        if (!containsPropertyIgnoreCase(properties, "trustServerCertificate")) {
            properties.setProperty("trustServerCertificate", "false");
        }
        properties.setProperty("loginTimeout", String.valueOf(config.getConnectTimeoutSeconds()));
        properties.setProperty("socketTimeout", String.valueOf(config.getSocketTimeoutSeconds() * 1000L));
        return properties;
    }

    @Override
    public String defaultValidationQuery() { return "SELECT 1"; }

    @Override
    public boolean isAuthenticationFailure(SQLException exception) {
        return matches(exception,
                Collections.singleton("28000"),
                // 18456 login failed, 18470 account disabled, 18487 password expired, 18488 must change password.
                new HashSet<Integer>(Arrays.asList(18456, 18470, 18487, 18488)),
                "login failed for user");
    }
}
