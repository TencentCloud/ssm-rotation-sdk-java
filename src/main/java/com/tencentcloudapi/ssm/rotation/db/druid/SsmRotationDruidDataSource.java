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

package com.tencentcloudapi.ssm.rotation.db.druid;

import com.alibaba.druid.pool.DruidConnectionHolder;
import com.alibaba.druid.pool.DruidDataSource;
import com.alibaba.druid.pool.DruidPooledConnection;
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
 * 基于 Druid 连接池的 SSM 凭据轮转数据源
 * 
 * <p>封装 {@link DruidDataSource} 和 {@link DynamicSecretRotationDb}，实现凭据轮转与连接池的自动联动。
 * 用户只需替换原有的 DataSource 配置，即可实现零改造接入 SSM 凭据轮转。</p>
 * 
 * <h2>核心特性</h2>
 * <ul>
 *   <li>实现标准 {@link DataSource} 接口，可直接替换原有数据源</li>
 *   <li>凭据轮转时创建并校验独立的新连接池代际</li>
 *   <li>原子切换后排空旧代际连接，新借用使用新代际</li>
 *   <li>支持 Builder 模式配置，提供合理默认值</li>
 *   <li>支持传入自定义 DruidDataSource 进行精细配置</li>
 * </ul>
 * 
 * <h2>使用示例</h2>
 * <pre>{@code
 * // 快速使用
 * DataSource dataSource = SsmRotationDruidDataSource.builder()
 *         .rotationConfig(config)
 *         .maxActive(20)
 *         .minIdle(5)
 *         .build();
 * 
 * // 像普通 DataSource 一样使用
 * try (Connection conn = dataSource.getConnection()) {
 *     // 执行数据库操作，凭据轮转完全透明
 * }
 * 
 * // Spring Boot 集成
 * {@literal @}Bean
 * public DataSource dataSource() throws SsmRotationException {
 *     return SsmRotationDruidDataSource.builder()
 *             .rotationConfig(config)
 *             .build();
 * }
 * }</pre>
 * 
 * @author tencentcloud
 * @since 1.0.0
 */
@Slf4j
public class SsmRotationDruidDataSource extends AbstractSsmRotationDataSource<DruidDataSource> {

    private SsmRotationDruidDataSource(DynamicSecretRotationDb rotationDb,
                                       PoolGenerationManager<DruidDataSource> generationManager) {
        super(rotationDb, generationManager, "DruidDataSource");
    }

    /**
     * 创建 Builder
     * 
     * @return Builder 实例
     */
    public static Builder builder() {
        return new Builder();
    }

    // ==================== 高级访问 ====================

    /**
     * 获取底层 Druid 数据源（高级用户使用）
     * 
     * <p>可用于获取 Druid 的监控统计信息、配置调整等。</p>
     * 
     * @return Druid 数据源实例
     */
    public DruidDataSource getDruidDataSource() {
        return getDelegateDataSource();
    }

    // ==================== Builder ====================

    /**
     * SsmRotationDruidDataSource 构建器
     * 
     * <p>提供两种使用方式：</p>
     * <ul>
     *   <li><b>简单模式</b>：通过 Builder 参数配置 Druid，适合大多数场景</li>
     *   <li><b>高级模式</b>：传入自定义 DruidDataSource，适合需要精细配置的场景</li>
     * </ul>
     */
    public static class Builder {

        // ==================== 必填参数 ====================

        /**
         * SSM 凭据轮转配置（必填）
         */
        private DynamicSecretRotationConfig rotationConfig;

        // ==================== Druid 连接池参数（可选，提供合理默认值） ====================

        private int maxActive = 20;
        private int minIdle = 5;
        private int initialSize = 5;
        private long maxWait = 60000;
        private long timeBetweenEvictionRunsMillis = 60000;
        private long minEvictableIdleTimeMillis = 300000;
        private String validationQuery;
        private boolean testWhileIdle = true;
        private boolean testOnBorrow = false;
        private boolean testOnReturn = false;
        private boolean keepAlive = true;
        private long keepAliveBetweenTimeMillis = 120000;

        /**
         * 扩展属性：用于设置 SDK 未显式暴露的 Druid 原生参数
         * <p>key 为 Druid setter 方法名去掉 "set" 前缀后首字母小写的属性名，
         * 例如 "maxEvictableIdleTimeMillis"、"phyTimeoutMillis" 等。</p>
         * <p>extraProperties 在显式参数（如 maxActive、minIdle 等）之后应用，同名配置以 extraProperties 为准。</p>
         */
        private java.util.Map<String, Object> extraProperties;

        /**
         * 高级模式：用户自定义的 DruidDataSource
         * 如果设置了此项，上面的 Druid 参数将被忽略
         */
        private DruidDataSource customDruidDataSource;

        // ==================== Builder 方法 ====================

        /**
         * 设置 SSM 凭据轮转配置（必填）
         */
        public Builder rotationConfig(DynamicSecretRotationConfig rotationConfig) {
            this.rotationConfig = rotationConfig;
            return this;
        }

        /**
         * 设置最大活跃连接数，默认 20
         */
        public Builder maxActive(int maxActive) {
            this.maxActive = maxActive;
            return this;
        }

        /**
         * 设置最小空闲连接数，默认 5
         */
        public Builder minIdle(int minIdle) {
            this.minIdle = minIdle;
            return this;
        }

        /**
         * 设置初始连接数，默认 5
         */
        public Builder initialSize(int initialSize) {
            this.initialSize = initialSize;
            return this;
        }

        /**
         * 设置获取连接最大等待时间（毫秒），默认 60000
         */
        public Builder maxWait(long maxWait) {
            this.maxWait = maxWait;
            return this;
        }

        /**
         * 设置检测间隔时间（毫秒），默认 60000
         */
        public Builder timeBetweenEvictionRunsMillis(long timeBetweenEvictionRunsMillis) {
            this.timeBetweenEvictionRunsMillis = timeBetweenEvictionRunsMillis;
            return this;
        }

        /**
         * 设置连接最小空闲时间（毫秒），默认 300000
         */
        public Builder minEvictableIdleTimeMillis(long minEvictableIdleTimeMillis) {
            this.minEvictableIdleTimeMillis = minEvictableIdleTimeMillis;
            return this;
        }

        /**
         * 设置验证查询 SQL；未设置时使用数据库方言默认值（内置 MySQL/PostgreSQL/SQL Server 为 "SELECT 1"）
         */
        public Builder validationQuery(String validationQuery) {
            this.validationQuery = validationQuery;
            return this;
        }

        /**
         * 设置空闲时是否检测连接有效性，默认 true
         */
        public Builder testWhileIdle(boolean testWhileIdle) {
            this.testWhileIdle = testWhileIdle;
            return this;
        }

        /**
         * 设置获取连接时是否检测有效性，默认 false
         */
        public Builder testOnBorrow(boolean testOnBorrow) {
            this.testOnBorrow = testOnBorrow;
            return this;
        }

        /**
         * 设置归还连接时是否检测有效性，默认 false
         */
        public Builder testOnReturn(boolean testOnReturn) {
            this.testOnReturn = testOnReturn;
            return this;
        }

        /**
         * 设置是否开启连接保活，默认 true
         * 
         * <p>开启后，Druid 会定期对 minIdle 以内的空闲连接进行保活探测，
         * 防止因 MySQL wait_timeout 超时导致连接被服务端断开。</p>
         */
        public Builder keepAlive(boolean keepAlive) {
            this.keepAlive = keepAlive;
            return this;
        }

        /**
         * 设置保活检测间隔时间（毫秒），默认 120000（2分钟）
         * 
         * <p>仅在 keepAlive=true 时生效。建议设置为小于 MySQL wait_timeout 的值。</p>
         */
        public Builder keepAliveBetweenTimeMillis(long keepAliveBetweenTimeMillis) {
            this.keepAliveBetweenTimeMillis = keepAliveBetweenTimeMillis;
            return this;
        }

        /**
         * 设置扩展属性，用于配置 SDK 未显式暴露的 Druid 原生参数
         *
         * <p>通过此方法可以设置任意 Druid 支持的参数，无需等待 SDK 升级。
         * 例如：maxEvictableIdleTimeMillis、phyTimeoutMillis、removeAbandoned 等。</p>
         *
         * @param extraProperties 扩展属性 Map，key 为属性名，value 为属性值
         */
        public Builder extraProperties(java.util.Map<String, Object> extraProperties) {
            this.extraProperties = extraProperties;
            return this;
        }

        /**
         * 高级模式：传入自定义的 DruidDataSource
         * 
         * <p>如果设置了此项，Builder 中的 Druid 参数（maxActive、minIdle 等）将被忽略。
         * SDK 会自动设置 url、username、password，其他配置由用户自行控制。</p>
         * 
         * <p><b>注意：</b>传入的 DruidDataSource 不要调用 init()，SDK 会在配置完成后自动初始化。</p>
         */
        public Builder customDruidDataSource(DruidDataSource customDruidDataSource) {
            this.customDruidDataSource = customDruidDataSource;
            return this;
        }

        /**
         * 构建 SsmRotationDruidDataSource
         * 
         * @return SsmRotationDruidDataSource 实例
         * @throws SsmRotationException 当配置无效或初始化失败时抛出
         */
        public SsmRotationDruidDataSource build() throws SsmRotationException {
            if (rotationConfig == null) {
                throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                        "rotationConfig cannot be null");
            }

            DynamicSecretRotationDb rotationDb = new DynamicSecretRotationDb(rotationConfig);
            DruidDataSource initial = null;
            PoolGenerationManager<DruidDataSource> manager = null;
            try {
                DruidDataSource template;
                if (customDruidDataSource != null) {
                    template = customDruidDataSource;
                } else {
                    template = new DruidDataSource();
                    template.setMaxActive(maxActive);
                    template.setMinIdle(minIdle);
                    template.setInitialSize(initialSize);
                    template.setMaxWait(maxWait);
                    template.setTimeBetweenEvictionRunsMillis(timeBetweenEvictionRunsMillis);
                    template.setMinEvictableIdleTimeMillis(minEvictableIdleTimeMillis);
                    template.setValidationQuery(isBlank(validationQuery)
                            ? rotationDb.getDefaultValidationQuery() : validationQuery);
                    template.setTestWhileIdle(testWhileIdle);
                    template.setTestOnBorrow(testOnBorrow);
                    template.setTestOnReturn(testOnReturn);
                    template.setKeepAlive(keepAlive);
                    template.setKeepAliveBetweenTimeMillis(keepAliveBetweenTimeMillis);
                    ExtraPropertiesApplier.apply(template, extraProperties);
                }

                String candidateValidationQuery = template.getValidationQuery();
                if (candidateValidationQuery == null || candidateValidationQuery.trim().isEmpty()) {
                    candidateValidationQuery = rotationDb.getDefaultValidationQuery();
                }
                final DruidDataSource poolTemplate = template;
                PoolFactory<DruidDataSource> factory = (snapshot, generationId) ->
                        createPool(rotationDb, poolTemplate, snapshot);
                DynamicSecretRotationDb.SnapshotState initialState = currentState(rotationDb);
                String initialGeneration = initialState.getGenerationId();
                initial = factory.create(initialState.getSnapshot(), initialGeneration);
                manager = new PoolGenerationManager<DruidDataSource>(initial,
                        initialGeneration, factory, new DruidLifecycle(),
                        candidateValidationQuery, rotationConfig.getValidationTimeoutSeconds(),
                        rotationConfig.getDrainTimeoutMs());
                manager.validateActive();
                log.info("SsmRotationDruidDataSource initialized, type={}, generation={}",
                        rotationDb.getDatabaseDialect().id(), rotationDb.getCurrentGenerationId());
                return new SsmRotationDruidDataSource(rotationDb, manager);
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
                        "Failed to initialize DruidDataSource: " + e.getMessage(), e);
            }
        }

        private static DruidDataSource createPool(DynamicSecretRotationDb rotationDb,
                                                  DruidDataSource template,
                                                  AccountSnapshot snapshot) throws Exception {
            DruidDataSource candidate = template.cloneDruidDataSource();
            if (candidate == null) {
                throw new IllegalStateException("DruidDataSource template could not be cloned");
            }
            try {
                candidate.setUrl(rotationDb.buildJdbcUrl());
                Properties properties = rotationDb.buildConnectionProperties(snapshot.getAccount());
                if (properties == null) {
                    properties = legacyProperties(snapshot.getAccount());
                }
                candidate.setUsername(properties.getProperty("user"));
                candidate.setPassword(properties.getProperty("password"));
                properties.remove("user");
                properties.remove("password");
                Properties mergedProperties = sanitize(candidate.getConnectProperties());
                mergedProperties.putAll(properties);
                candidate.setConnectProperties(mergedProperties);
                candidate.init();
                return candidate;
            } catch (Exception e) {
                candidate.close();
                throw e;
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
    }

    private static final class DruidLifecycle implements PoolLifecycle<DruidDataSource> {
        @Override
        public void beginDrain(DruidDataSource dataSource) {
            dataSource.setKeepAlive(false);
            dataSource.setMinIdle(0);
            dataSource.shrink(true, true);
        }

        @Override
        public void discard(DruidDataSource dataSource, Connection connection) throws SQLException {
            if (connection instanceof DruidPooledConnection) {
                DruidPooledConnection pooled = (DruidPooledConnection) connection;
                DruidConnectionHolder holder = pooled.getConnectionHolder();
                if (holder != null) {
                    pooled.disable();
                    dataSource.discardConnection(holder);
                    return;
                }
            }
            connection.close();
        }

        @Override
        public void close(DruidDataSource dataSource) { dataSource.close(); }

        @Override
        public boolean isHealthy(DruidDataSource dataSource) { return !dataSource.isClosed(); }
    }

}
