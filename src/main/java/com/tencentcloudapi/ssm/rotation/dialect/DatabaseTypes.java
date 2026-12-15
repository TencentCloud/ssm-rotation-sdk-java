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

package com.tencentcloudapi.ssm.rotation.dialect;

/**
 * Canonical database type identifiers.
 *
 * <p>Database types are strings rather than an enum so third-party dialects can
 * be added without changing the SDK core. These constants cover built-in dialects;
 * an extension uses its own stable string identifier.</p>
 *
 * @since 1.1.0
 */
public final class DatabaseTypes {

    /** MySQL and protocol-compatible deployments using the MySQL JDBC driver. */
    public static final String MYSQL = "mysql";

    /** PostgreSQL database type. */
    public static final String POSTGRESQL = "postgresql";

    /** Microsoft SQL Server database type using SQL Authentication. */
    public static final String SQLSERVER = "sqlserver";

    private DatabaseTypes() {
    }
}
