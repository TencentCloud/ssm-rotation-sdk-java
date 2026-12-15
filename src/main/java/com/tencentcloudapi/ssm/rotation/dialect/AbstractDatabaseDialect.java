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

import java.net.URLDecoder;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Common safe property and exception-chain handling for built-in dialects.
 */
public abstract class AbstractDatabaseDialect implements DatabaseDialect {

    /** Lower-case names that would override the endpoint, database or identity chosen by the SDK. */
    private static final Set<String> SENSITIVE_PROPERTY_NAMES = lowerCaseSet(
            "user", "username", "password", "host", "port", "databaseName",
            // MySQL Connector/J
            "dbname",
            // PostgreSQL JDBC
            "PGHOST", "PGPORT", "PGDBNAME",
            // Microsoft SQL Server JDBC
            "serverName", "portNumber", "database", "instanceName",
            "integratedSecurity", "authentication", "accessToken");

    /** Lower-case driver properties that enable deserialization or local file reads. */
    private static final Set<String> DANGEROUS_PROPERTY_NAMES = lowerCaseSet(
            "autoDeserialize", "allowLoadLocalInfile", "allowLoadLocalInfileInPath", "allowUrlInLocalInfile");

    private static final Pattern PROPERTY_KEY = Pattern.compile("[A-Za-z0-9_.\\-]+");
    private static final Pattern HOST_NAME = Pattern.compile("[A-Za-z0-9_.\\-]+");
    private static final Pattern IPV6_LITERAL = Pattern.compile("[0-9A-Fa-f:.]+");

    @Override
    public Set<String> aliases() {
        return Collections.emptySet();
    }

    protected final Properties baseProperties(DatabaseConnectionConfig config, DbAccount account)
            throws SsmRotationException {
        if (config == null) {
            throw configError("database connection config cannot be null");
        }
        if (account == null || isBlank(account.getUserName()) || account.getPassword() == null) {
            throw configError("database account is incomplete");
        }

        Properties properties = new Properties();
        if (!DatabaseTypes.MYSQL.equals(id())) {
            // MySQL keeps legacy parameters in the URL query (see MySqlDialect).
            for (Map.Entry<String, String> entry : legacyParameters(config).entrySet()) {
                properties.setProperty(entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<String, String> entry : config.getJdbcProperties().entrySet()) {
            putUserProperty(properties, entry.getKey(), entry.getValue());
        }
        properties.setProperty("user", account.getUserName());
        properties.setProperty("password", account.getPassword());
        return properties;
    }

    protected final String endpoint(DatabaseConnectionConfig config) throws SsmRotationException {
        if (config == null || isBlank(config.getHost())) {
            throw configError("database host cannot be null or empty");
        }
        int port = config.getPort() == null ? defaultPort() : config.getPort();
        if (port <= 0 || port > 65535) {
            throw configError("database port must be between 1 and 65535");
        }
        String host = config.getHost().trim();
        boolean bracketed = host.startsWith("[") || host.endsWith("]");
        if (bracketed) {
            if (host.length() < 3 || !host.startsWith("[") || !host.endsWith("]")) {
                throw configError("database host has unbalanced IPv6 brackets");
            }
            host = host.substring(1, host.length() - 1);
        }
        if (host.indexOf(':') >= 0) {
            // A valid IPv6 literal always has at least two colons; one colon means "host:port".
            if (!IPV6_LITERAL.matcher(host).matches() || host.indexOf(':') == host.lastIndexOf(':')) {
                throw configError("database host must be a host name, IPv4 or IPv6 address without a port");
            }
            return "[" + host + "]:" + port;
        }
        if (bracketed || !HOST_NAME.matcher(host).matches()) {
            throw configError("database host contains invalid characters");
        }
        return host + ":" + port;
    }

    protected final String databaseName(DatabaseConnectionConfig config) throws SsmRotationException {
        String name = config.getDatabaseName();
        if (isBlank(name)) {
            return null;
        }
        if (name.indexOf('/') >= 0 || name.indexOf('?') >= 0 || name.indexOf('#') >= 0
                || name.indexOf(';') >= 0 || name.indexOf('\0') >= 0) {
            throw configError("database name contains invalid JDBC URL characters");
        }
        return name;
    }

    protected final boolean matches(SQLException exception,
                                    Set<String> sqlStates,
                                    Set<Integer> vendorCodes,
                                    String... messageFragments) {
        if (exception == null) {
            return false;
        }
        Set<Throwable> visited = Collections.newSetFromMap(
                new java.util.IdentityHashMap<Throwable, Boolean>());
        java.util.ArrayDeque<Throwable> pending = new java.util.ArrayDeque<Throwable>();
        pending.add(exception);
        while (!pending.isEmpty()) {
            Throwable current = pending.removeFirst();
            if (!visited.add(current)) {
                continue;
            }
            if (current instanceof SQLException) {
                SQLException sqlException = (SQLException) current;
                String state = sqlException.getSQLState();
                if (state != null && sqlStates.contains(state.toUpperCase(Locale.ROOT))) {
                    return true;
                }
                if (vendorCodes.contains(sqlException.getErrorCode())) {
                    return true;
                }
                if ((state == null || state.isEmpty()) && sqlException.getErrorCode() == 0
                        && containsMessage(sqlException.getMessage(), messageFragments)) {
                    return true;
                }
                SQLException next = sqlException.getNextException();
                if (next != null && next != sqlException) {
                    pending.addLast(next);
                }
            }
            if (current.getCause() != null && current.getCause() != current) {
                pending.addLast(current.getCause());
            }
        }
        return false;
    }

    protected final SsmRotationException configError(String message) {
        return new SsmRotationException(SsmRotationException.ERROR_CONFIG, message);
    }

    protected final boolean containsPropertyIgnoreCase(Properties properties, String name) {
        for (String propertyName : properties.stringPropertyNames()) {
            if (propertyName.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Parses and validates the legacy {@code a=b&c=d} parameter string. Keys and values are
     * URL-decoded exactly once, the same way JDBC drivers decode URL queries, so encoded
     * names cannot bypass the protected and dangerous property checks.
     */
    protected final Map<String, String> legacyParameters(DatabaseConnectionConfig config)
            throws SsmRotationException {
        Map<String, String> parameters = new LinkedHashMap<String, String>();
        String paramStr = config.getLegacyParamStr();
        if (isBlank(paramStr)) {
            return parameters;
        }
        paramStr = paramStr.trim();
        if (paramStr.startsWith("?")) {
            // 1.0.x accepted a URL-style "?a=b" query; the separator is not part of the first key.
            paramStr = paramStr.substring(1);
        }
        for (String pair : paramStr.split("&")) {
            if (pair.trim().isEmpty()) {
                continue;
            }
            int index = pair.indexOf('=');
            if (index <= 0) {
                throw configError("invalid legacy JDBC parameter: each entry must be key=value");
            }
            String key = decode(pair.substring(0, index)).trim();
            if (!PROPERTY_KEY.matcher(key).matches()) {
                throw configError("invalid legacy JDBC parameter name");
            }
            String value = decode(pair.substring(index + 1)).trim();
            checkUserProperty(key, value);
            parameters.put(key, value);
        }
        return parameters;
    }

    private void putUserProperty(Properties target, String key, String value) throws SsmRotationException {
        checkUserProperty(key, value);
        target.setProperty(key.trim(), value);
    }

    private void checkUserProperty(String key, String value) throws SsmRotationException {
        if (isBlank(key) || value == null) {
            throw configError("JDBC property key and value cannot be null or empty");
        }
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        if (SENSITIVE_PROPERTY_NAMES.contains(normalized)) {
            throw configError("JDBC property cannot override connection identity: " + key.trim());
        }
        if (DANGEROUS_PROPERTY_NAMES.contains(normalized)) {
            throw configError("JDBC property is not allowed for security reasons: " + key.trim());
        }
    }

    private String decode(String text) throws SsmRotationException {
        try {
            return URLDecoder.decode(text, "UTF-8");
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new IllegalStateException("UTF-8 is unavailable", impossible);
        } catch (IllegalArgumentException malformed) {
            throw configError("invalid URL encoding in legacy JDBC parameters");
        }
    }

    private static Set<String> lowerCaseSet(String... names) {
        Set<String> set = new HashSet<String>();
        for (String name : names) {
            set.add(name.toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableSet(set);
    }

    private static boolean containsMessage(String message, String... fragments) {
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        for (String fragment : fragments) {
            if (lower.contains(fragment.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    protected static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
