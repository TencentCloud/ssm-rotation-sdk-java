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

package com.tencentcloudapi.ssm.rotation.db.hikari;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.tencentcloudapi.ssm.rotation.SsmRotationException;
import com.tencentcloudapi.ssm.rotation.config.DynamicSecretRotationConfig;
import com.tencentcloudapi.ssm.rotation.db.AbstractSsmRotationDataSource;
import com.tencentcloudapi.ssm.rotation.db.DynamicSecretRotationDb;
import com.tencentcloudapi.ssm.rotation.db.ExtraPropertiesApplier;
import com.tencentcloudapi.ssm.rotation.db.pool.PoolFactory;
import com.tencentcloudapi.ssm.rotation.db.pool.PoolGenerationManager;
import com.tencentcloudapi.ssm.rotation.db.pool.PoolLifecycle;
import com.tencentcloudapi.ssm.rotation.ssm.AccountSnapshot;
import com.tencentcloudapi.ssm.rotation.ssm.DbAccount;
import lombok.extern.slf4j.Slf4j;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Properties;

/**
 * 基于 HikariCP 连接池的 SSM 凭据轮转数据源
 * 
 * <p>封装 {@link HikariDataSource} 和 {@link DynamicSecretRotationDb}，实现凭据轮转与连接池的自动联动。
 * 用户只需替换原有的 DataSource 配置，即可实现零改造接入 SSM 凭据轮转。</p>
 * 
 * <h2>核心特性</h2>
 * <ul>
 *   <li>实现标准 {@link DataSource} 接口，可直接替换原有数据源</li>
 *   <li>凭据轮转时创建并校验独立的新连接池代际</li>
 *   <li>原子切换后排空旧代际连接（softEvictConnections）</li>
 *   <li>支持 Builder 模式配置，提供合理默认值</li>
 *   <li>支持传入自定义 HikariConfig 进行精细配置</li>
 * </ul>
 * 
 * <h2>使用示例</h2>
 * <pre>{@code
 * DataSource dataSource = SsmRotationHikariDataSource.builder()
 *         .rotationConfig(config)
 *         .maximumPoolSize(20)
 *         .minimumIdle(5)
 *         .build();
 * 
 * try (Connection conn = dataSource.getConnection()) {
 *     // 执行数据库操作，凭据轮转完全透明
 * }
 * }</pre>
 * 
 * @author tencentcloud
 * @since 1.0.0
 */
@Slf4j
public class SsmRotationHikariDataSource extends AbstractSsmRotationDataSource<HikariDataSource> {

    private SsmRotationHikariDataSource(DynamicSecretRotationDb rotationDb,
                                        PoolGenerationManager<HikariDataSource> generationManager) {
        super(rotationDb, generationManager, "HikariDataSource");
    }

    public static Builder builder() {
        return new Builder();
    }

    // ==================== 高级访问 ====================

    /**
     * 获取底层 HikariCP 数据源
     */
    public HikariDataSource getHikariDataSource() {
        return getDelegateDataSource();
    }

    @Override
    protected boolean isDelegateHealthy(HikariDataSource delegateDataSource) {
        return delegateDataSource.isRunning();
    }

    // ==================== Builder ====================

    /**
     * SsmRotationHikariDataSource 构建器
     * 
     * <p>提供两种使用方式：</p>
     * <ul>
     *   <li><b>简单模式</b>：通过 Builder 参数配置 HikariCP</li>
     *   <li><b>高级模式</b>：传入自定义 HikariConfig</li>
     * </ul>
     */
    public static class Builder {

        private DynamicSecretRotationConfig rotationConfig;

        // HikariCP 连接池参数（可选，提供合理默认值）
        private int maximumPoolSize = 20;
        private int minimumIdle = 5;
        private long connectionTimeout = 30000;
        private long idleTimeout = 600000;
        private long maxLifetime = 1800000;
        private String connectionTestQuery;
        private String poolName = "SSM-Rotation-HikariPool";

        /**
         * 扩展属性：用于设置 SDK 未显式暴露的 HikariCP 原生参数
         */
        private java.util.Map<String, Object> extraProperties;

        /**
         * 高级模式：用户自定义的 HikariConfig
         */
        private HikariConfig customHikariConfig;

        public Builder rotationConfig(DynamicSecretRotationConfig rotationConfig) {
            this.rotationConfig = rotationConfig;
            return this;
        }

        /**
         * 设置最大连接数，默认 20
         */
        public Builder maximumPoolSize(int maximumPoolSize) {
            this.maximumPoolSize = maximumPoolSize;
            return this;
        }

        /**
         * 设置最小空闲连接数，默认 5
         */
        public Builder minimumIdle(int minimumIdle) {
            this.minimumIdle = minimumIdle;
            return this;
        }

        /**
         * 设置连接超时时间（毫秒），默认 30000
         */
        public Builder connectionTimeout(long connectionTimeout) {
            this.connectionTimeout = connectionTimeout;
            return this;
        }

        /**
         * 设置空闲超时时间（毫秒），默认 600000
         */
        public Builder idleTimeout(long idleTimeout) {
            this.idleTimeout = idleTimeout;
            return this;
        }

        /**
         * 设置连接最大生命周期（毫秒），默认 1800000
         * <p>建议设置为小于凭据轮转间隔，确保连接在轮转前自然淘汰</p>
         */
        public Builder maxLifetime(long maxLifetime) {
            this.maxLifetime = maxLifetime;
            return this;
        }

        /**
         * 设置连接测试查询 SQL；未设置时使用数据库方言默认值（内置 MySQL/PostgreSQL/SQL Server 为 "SELECT 1"）
         */
        public Builder connectionTestQuery(String connectionTestQuery) {
            this.connectionTestQuery = connectionTestQuery;
            return this;
        }

        /**
         * 设置连接池名称，默认 "SSM-Rotation-HikariPool"
         */
        public Builder poolName(String poolName) {
            this.poolName = poolName;
            return this;
        }

        /**
         * 设置扩展属性，用于配置 SDK 未显式暴露的 HikariCP 原生参数
         *
         * <p>通过此方法可以设置任意 HikariCP 支持的参数，无需等待 SDK 升级。
         * 例如：leakDetectionThreshold、registerMbeans 等。</p>
         */
        public Builder extraProperties(java.util.Map<String, Object> extraProperties) {
            this.extraProperties = extraProperties;
            return this;
        }

        /**
         * 高级模式：传入自定义的 HikariConfig
         * 
         * <p>SDK 会自动设置 jdbcUrl、username、password，其他配置由用户自行控制。</p>
         */
        public Builder customHikariConfig(HikariConfig customHikariConfig) {
            this.customHikariConfig = customHikariConfig;
            return this;
        }

        public SsmRotationHikariDataSource build() throws SsmRotationException {
            if (rotationConfig == null) {
                throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                        "rotationConfig cannot be null");
            }

            DynamicSecretRotationDb rotationDb = new DynamicSecretRotationDb(rotationConfig);
            HikariDataSource initial = null;
            PoolGenerationManager<HikariDataSource> manager = null;
            try {
                HikariConfig template;
                if (customHikariConfig != null) {
                    rejectCredentialProperties(customHikariConfig.getDataSourceProperties());
                    template = copyHikariConfig(customHikariConfig);
                } else {
                    template = new HikariConfig();
                    template.setMaximumPoolSize(maximumPoolSize);
                    template.setMinimumIdle(minimumIdle);
                    template.setConnectionTimeout(connectionTimeout);
                    template.setIdleTimeout(idleTimeout);
                    template.setMaxLifetime(maxLifetime);
                    template.setConnectionTestQuery(isBlank(connectionTestQuery)
                            ? rotationDb.getDefaultValidationQuery() : connectionTestQuery);
                    template.setPoolName(poolName);
                    ExtraPropertiesApplier.apply(template, extraProperties);
                    rejectCredentialProperties(template.getDataSourceProperties());
                }

                String validationQuery = template.getConnectionTestQuery();
                if (validationQuery == null || validationQuery.trim().isEmpty()) {
                    validationQuery = rotationDb.getDefaultValidationQuery();
                }
                final String candidateValidationQuery = validationQuery;
                PoolFactory<HikariDataSource> factory = (snapshot, generationId) ->
                        createPool(rotationDb, template, snapshot, generationId);
                DynamicSecretRotationDb.SnapshotState initialState = currentState(rotationDb);
                String initialGeneration = initialState.getGenerationId();
                initial = factory.create(initialState.getSnapshot(), initialGeneration);
                manager = new PoolGenerationManager<HikariDataSource>(initial,
                        initialGeneration, factory, new HikariLifecycle(),
                        candidateValidationQuery, rotationConfig.getValidationTimeoutSeconds(),
                        rotationConfig.getDrainTimeoutMs());
                manager.validateActive();
                log.info("SsmRotationHikariDataSource initialized, type={}, generation={}",
                        rotationDb.getDatabaseDialect().id(), rotationDb.getCurrentGenerationId());
                return new SsmRotationHikariDataSource(rotationDb, manager);
            } catch (Exception | Error e) {
                if (manager != null) {
                    manager.close();
                } else if (initial != null) {
                    initial.close();
                }
                rotationDb.close();
                if (e instanceof Error) {
                    throw (Error) e;
                }
                throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                        "Failed to initialize HikariDataSource: " + e.getMessage(), e);
            }
        }

        private static HikariDataSource createPool(DynamicSecretRotationDb rotationDb,
                                                   HikariConfig template,
                                                   AccountSnapshot snapshot,
                                                   String generationId) throws Exception {
            HikariConfig candidate = copyHikariConfig(template);
            candidate.setJdbcUrl(rotationDb.buildJdbcUrl());
            Properties properties = rotationDb.buildConnectionProperties(snapshot.getAccount());
            if (properties == null) {
                properties = legacyProperties(snapshot.getAccount());
            }
            candidate.setUsername(properties.getProperty("user"));
            candidate.setPassword(properties.getProperty("password"));
            properties.remove("user");
            properties.remove("password");
            Properties mergedProperties = sanitize(candidate.getDataSourceProperties());
            mergedProperties.putAll(properties);
            candidate.setDataSourceProperties(mergedProperties);
            String baseName = candidate.getPoolName();
            if (baseName != null && !baseName.trim().isEmpty()) {
                candidate.setPoolName(baseName + "-" + safeGeneration(generationId));
            }
            return new HikariDataSource(candidate);
        }

        private static HikariConfig copyHikariConfig(HikariConfig source) {
            HikariConfig copy = new HikariConfig();
            if (source.getCatalog() != null) {
                copy.setCatalog(source.getCatalog());
            }
            if (source.getConnectionTimeout() >= 250) {
                copy.setConnectionTimeout(source.getConnectionTimeout());
            }
            if (source.getIdleTimeout() >= 0) {
                copy.setIdleTimeout(source.getIdleTimeout());
            }
            if (source.getLeakDetectionThreshold() >= 0) {
                copy.setLeakDetectionThreshold(source.getLeakDetectionThreshold());
            }
            if (source.getMaxLifetime() >= 0) {
                copy.setMaxLifetime(source.getMaxLifetime());
            }
            if (source.getMaximumPoolSize() > 0) {
                copy.setMaximumPoolSize(source.getMaximumPoolSize());
            }
            if (source.getMinimumIdle() >= 0) {
                copy.setMinimumIdle(source.getMinimumIdle());
            }
            if (source.getValidationTimeout() >= 250) {
                copy.setValidationTimeout(source.getValidationTimeout());
            }
            if (source.getConnectionTestQuery() != null) {
                copy.setConnectionTestQuery(source.getConnectionTestQuery());
            }
            if (source.getConnectionInitSql() != null) {
                copy.setConnectionInitSql(source.getConnectionInitSql());
            }
            if (source.getDriverClassName() != null) {
                copy.setDriverClassName(source.getDriverClassName());
            }
            copy.setAutoCommit(source.isAutoCommit());
            copy.setAllowPoolSuspension(source.isAllowPoolSuspension());
            copy.setInitializationFailTimeout(source.getInitializationFailTimeout());
            copy.setIsolateInternalQueries(source.isIsolateInternalQueries());
            if (source.getMetricsTrackerFactory() != null) {
                copy.setMetricsTrackerFactory(source.getMetricsTrackerFactory());
            } else if (source.getMetricRegistry() != null) {
                copy.setMetricRegistry(source.getMetricRegistry());
            }
            if (source.getHealthCheckRegistry() != null) {
                copy.setHealthCheckRegistry(source.getHealthCheckRegistry());
            }
            if (source.getHealthCheckProperties() != null && !source.getHealthCheckProperties().isEmpty()) {
                Properties healthProps = new Properties();
                healthProps.putAll(source.getHealthCheckProperties());
                copy.setHealthCheckProperties(healthProps);
            }
            if (source.getKeepaliveTime() >= 0) {
                copy.setKeepaliveTime(source.getKeepaliveTime());
            }
            copy.setReadOnly(source.isReadOnly());
            copy.setRegisterMbeans(source.isRegisterMbeans());
            if (source.getPoolName() != null) {
                copy.setPoolName(source.getPoolName());
            }
            if (source.getScheduledExecutor() != null) {
                copy.setScheduledExecutor(source.getScheduledExecutor());
            }
            if (source.getTransactionIsolation() != null) {
                copy.setTransactionIsolation(source.getTransactionIsolation());
            }
            if (source.getSchema() != null) {
                copy.setSchema(source.getSchema());
            }
            if (source.getExceptionOverrideClassName() != null) {
                copy.setExceptionOverrideClassName(source.getExceptionOverrideClassName());
            }
            if (source.getThreadFactory() != null) {
                copy.setThreadFactory(source.getThreadFactory());
            }
            Properties cleanProps = sanitize(source.getDataSourceProperties());
            if (!cleanProps.isEmpty()) {
                copy.setDataSourceProperties(cleanProps);
            }
            return copy;
        }

        private static void rejectCredentialProperties(Properties source) throws SsmRotationException {
            if (source == null || source.isEmpty()) {
                return;
            }
            for (String name : source.stringPropertyNames()) {
                String normalized = name.trim().toLowerCase(Locale.ROOT);
                if ("user".equals(normalized) || "username".equals(normalized)
                        || "password".equals(normalized)) {
                    throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                            "Hikari dataSourceProperties cannot override managed database credentials: " + name);
                }
            }
        }

        private static Properties sanitize(Properties source) {
            Properties result = new Properties();
            if (source != null) {
                result.putAll(source);
            }
            for (String name : result.stringPropertyNames().toArray(new String[0])) {
                String normalized = name.trim().toLowerCase(Locale.ROOT);
                if ("user".equals(normalized) || "username".equals(normalized)
                        || "password".equals(normalized)) {
                    result.remove(name);
                }
            }
            return result;
        }

        private static Properties legacyProperties(DbAccount account) {
            Properties properties = new Properties();
            properties.setProperty("user", account.getUserName());
            properties.setProperty("password", account.getPassword());
            return properties;
        }

        private static boolean isBlank(String value) {
            return value == null || value.trim().isEmpty();
        }

        private static DynamicSecretRotationDb.SnapshotState currentState(DynamicSecretRotationDb rotationDb) {
            DynamicSecretRotationDb.SnapshotState state = rotationDb.getCurrentSnapshotState();
            if (state == null) {
                throw new IllegalStateException("rotation snapshot is not initialized");
            }
            return state;
        }

        private static String safeGeneration(String generationId) {
            return generationId.replaceAll("[^a-zA-Z0-9_-]", "_");
        }
    }

    private static final class HikariLifecycle implements PoolLifecycle<HikariDataSource> {
        @Override
        public void beginDrain(HikariDataSource dataSource) {
            dataSource.setMinimumIdle(0);
            if (dataSource.getHikariPoolMXBean() != null) {
                dataSource.getHikariPoolMXBean().softEvictConnections();
            }
        }

        @Override
        public void discard(HikariDataSource dataSource, Connection connection) throws SQLException {
            connection.close();
        }

        @Override
        public void close(HikariDataSource dataSource) { dataSource.close(); }

        @Override
        public boolean isHealthy(HikariDataSource dataSource) { return dataSource.isRunning(); }
    }

}
