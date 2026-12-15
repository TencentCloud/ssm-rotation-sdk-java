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

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** MySQL JDBC dialect. */
public final class MySqlDialect extends AbstractDatabaseDialect {

    @Override
    public String id() { return DatabaseTypes.MYSQL; }

    @Override
    public Set<String> aliases() { return Collections.singleton("cdb-mysql"); }

    @Override
    public String driverClassName() { return "com.mysql.cj.jdbc.Driver"; }

    @Override
    public int defaultPort() { return 3306; }

    @Override
    public String buildJdbcUrl(DatabaseConnectionConfig config) throws SsmRotationException {
        StringBuilder url = new StringBuilder("jdbc:mysql://").append(endpoint(config));
        String databaseName = databaseName(config);
        if (databaseName != null) {
            url.append('/').append(databaseName);
        }
        // Re-encode the validated parameters so the driver sees exactly what was checked.
        char separator = '?';
        for (Map.Entry<String, String> entry : legacyParameters(config).entrySet()) {
            url.append(separator).append(encode(entry.getKey())).append('=').append(encode(entry.getValue()));
            separator = '&';
        }
        return url.toString();
    }

    private static String encode(String text) {
        try {
            return URLEncoder.encode(text, "UTF-8");
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException("UTF-8 is unavailable", impossible);
        }
    }

    @Override
    public Properties buildConnectionProperties(DatabaseConnectionConfig config, DbAccount account)
            throws SsmRotationException {
        Properties properties = baseProperties(config, account);
        properties.setProperty("connectTimeout", String.valueOf(config.getConnectTimeoutSeconds() * 1000L));
        properties.setProperty("socketTimeout", String.valueOf(config.getSocketTimeoutSeconds() * 1000L));
        return properties;
    }

    @Override
    public String defaultValidationQuery() { return "SELECT 1"; }

    @Override
    public boolean isAuthenticationFailure(SQLException exception) {
        return matches(exception,
                Collections.singleton("28000"),
                new HashSet<Integer>(Arrays.asList(1044, 1045, 1698)),
                "access denied");
    }
}
