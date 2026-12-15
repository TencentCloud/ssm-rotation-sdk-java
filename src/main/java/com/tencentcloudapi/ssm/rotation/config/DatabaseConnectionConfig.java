/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 */

package com.tencentcloudapi.ssm.rotation.config;

import com.tencentcloudapi.ssm.rotation.dialect.DatabaseTypes;
import lombok.Builder;
import lombok.Getter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable, database-neutral connection description used by database dialects.
 *
 * <p>The configuration never contains database credentials. Username and password
 * are supplied from the current SSM account snapshot when a physical connection or
 * candidate pool is created.</p>
 *
 * @since 1.1.0
 */
@Getter
public final class DatabaseConnectionConfig {

    /** Canonical database identifier or a third-party dialect identifier. */
    private final String databaseType;

    /** Database host name, IPv4 address, or IPv6 address. */
    private final String host;

    /** Explicit port, or {@code null} to use the selected dialect's default. */
    private final Integer port;

    /** Optional logical database or catalog name. */
    private final String databaseName;

    /** Driver connection timeout in seconds; defaults to 5. */
    private final int connectTimeoutSeconds;

    /** Driver socket timeout in seconds; defaults to 5. */
    private final int socketTimeoutSeconds;

    /** Immutable vendor JDBC properties that cannot override connection identity. */
    private final Map<String, String> jdbcProperties;

    /** Legacy MySQL query parameters retained for SDK 1.x compatibility. */
    private final String legacyParamStr;

    @Builder
    private DatabaseConnectionConfig(String databaseType,
                                     String host,
                                     Integer port,
                                     String databaseName,
                                     int connectTimeoutSeconds,
                                     int socketTimeoutSeconds,
                                     Map<String, String> jdbcProperties,
                                     String legacyParamStr) {
        this.databaseType = normalizeType(databaseType);
        this.host = host;
        this.port = port;
        this.databaseName = databaseName;
        this.connectTimeoutSeconds = connectTimeoutSeconds <= 0 ? 5 : connectTimeoutSeconds;
        this.socketTimeoutSeconds = socketTimeoutSeconds <= 0 ? 5 : socketTimeoutSeconds;
        Map<String, String> copy = jdbcProperties == null
                ? new LinkedHashMap<String, String>()
                : new LinkedHashMap<String, String>(jdbcProperties);
        this.jdbcProperties = Collections.unmodifiableMap(copy);
        this.legacyParamStr = legacyParamStr;
    }

    /**
     * Converts the SDK 1.0.x configuration model to the recommended immutable model.
     *
     * @param config legacy database configuration
     * @return immutable database connection configuration
     */
    public static DatabaseConnectionConfig from(DbConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("config cannot be null");
        }
        return DatabaseConnectionConfig.builder()
                .databaseType(config.getDatabaseType())
                .host(config.getIpAddress())
                .port(config.getPort())
                .databaseName(config.getDbName())
                .connectTimeoutSeconds(config.getConnectTimeoutSeconds())
                .socketTimeoutSeconds(config.getSocketTimeoutSeconds())
                .jdbcProperties(config.getJdbcProperties())
                .legacyParamStr(config.getParamStr())
                .build();
    }

    private static String normalizeType(String databaseType) {
        if (databaseType == null || databaseType.trim().isEmpty()) {
            return DatabaseTypes.MYSQL;
        }
        return databaseType.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /** Builder methods added to Lombok's generated builder. */
    public static class DatabaseConnectionConfigBuilder {
        /**
         * Adds or replaces one structured JDBC property.
         *
         * @param name JDBC property name
         * @param value JDBC property value
         * @return this builder
         */
        public DatabaseConnectionConfigBuilder jdbcProperty(String name, String value) {
            if (this.jdbcProperties == null) {
                this.jdbcProperties = new LinkedHashMap<String, String>();
            }
            this.jdbcProperties.put(name, value);
            return this;
        }
    }
}
