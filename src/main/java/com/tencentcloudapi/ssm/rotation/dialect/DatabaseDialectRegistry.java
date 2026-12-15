/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */

package com.tencentcloudapi.ssm.rotation.dialect;

import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.dialect.builtin.MySqlDialect;
import com.tencentcloudapi.ssm.rotation.dialect.builtin.PostgreSqlDialect;
import com.tencentcloudapi.ssm.rotation.dialect.builtin.SqlServerDialect;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

/**
 * Immutable registry for built-in and ServiceLoader-provided database dialects.
 *
 * <p>Identifiers and aliases are normalized to lowercase. Duplicate identifiers fail
 * registry construction so that classpath order cannot silently change behavior.</p>
 *
 * @since 1.1.0
 */
public final class DatabaseDialectRegistry {

    private final Map<String, DatabaseDialect> dialects;

    /** Creates a registry containing built-in and ServiceLoader-provided dialects. */
    public DatabaseDialectRegistry() {
        this(Collections.<DatabaseDialect>emptyList());
    }

    /**
     * Creates a registry and appends explicitly supplied dialects.
     *
     * @param explicitDialects additional dialects; duplicate identifiers are rejected
     * @throws IllegalStateException when an identifier or alias is invalid or duplicated
     */
    public DatabaseDialectRegistry(Collection<? extends DatabaseDialect> explicitDialects) {
        List<DatabaseDialect> all = new ArrayList<DatabaseDialect>();
        all.add(new MySqlDialect());
        all.add(new PostgreSqlDialect());
        all.add(new SqlServerDialect());
        for (DatabaseDialect dialect : ServiceLoader.load(DatabaseDialect.class)) {
            all.add(dialect);
        }
        if (explicitDialects != null) {
            all.addAll(explicitDialects);
        }

        Map<String, DatabaseDialect> registered = new LinkedHashMap<String, DatabaseDialect>();
        for (DatabaseDialect dialect : all) {
            if (dialect == null) {
                throw new IllegalStateException("DatabaseDialect cannot be null");
            }
            register(registered, dialect.id(), dialect);
            Set<String> aliases = dialect.aliases();
            if (aliases == null) {
                continue;
            }
            for (String alias : aliases) {
                register(registered, alias, dialect);
            }
        }
        this.dialects = Collections.unmodifiableMap(registered);
    }

    /**
     * Resolves a canonical identifier or alias. A blank value resolves to MySQL for
     * compatibility with SDK 1.0.x.
     *
     * @param databaseType configured database identifier
     * @return matching dialect
     * @throws SsmRotationException when no dialect is registered for the identifier
     */
    public DatabaseDialect require(String databaseType) throws SsmRotationException {
        String normalized = normalize(databaseType);
        DatabaseDialect dialect = dialects.get(normalized);
        if (dialect == null) {
            throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                    "Unsupported databaseType: " + normalized + ". Registered types: " + dialects.keySet());
        }
        return dialect;
    }

    /**
     * Returns an immutable identifier-and-alias lookup map.
     *
     * @return registered lookup entries
     */
    public Map<String, DatabaseDialect> getDialects() {
        return dialects;
    }

    private static void register(Map<String, DatabaseDialect> target,
                                 String id,
                                 DatabaseDialect dialect) {
        if (dialect == null || id == null || id.trim().isEmpty()) {
            throw new IllegalStateException("DatabaseDialect id cannot be null or empty");
        }
        String normalized = normalize(id);
        DatabaseDialect previous = target.put(normalized, dialect);
        if (previous != null && previous.getClass() != dialect.getClass()) {
            throw new IllegalStateException("Duplicate DatabaseDialect id or alias: " + normalized);
        }
    }

    private static String normalize(String databaseType) {
        if (databaseType == null || databaseType.trim().isEmpty()) {
            return DatabaseTypes.MYSQL;
        }
        return databaseType.trim().toLowerCase(Locale.ROOT);
    }
}
