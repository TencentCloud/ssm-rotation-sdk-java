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

package com.tencentcloudapi.ssm.rotation.db.dbcp;

import org.apache.commons.dbcp2.BasicDataSource;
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
import java.time.Duration;
import java.beans.BeanInfo;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * 基于 Apache Commons DBCP2 连接池的 SSM 凭据轮转数据源
 * 
 * <p>封装 {@link BasicDataSource} 和 {@link DynamicSecretRotationDb}，实现凭据轮转与连接池的自动联动。
 * 用户只需替换原有的 DataSource 配置，即可实现零改造接入 SSM 凭据轮转。</p>
 * 
 * <h2>核心特性</h2>
 * <ul>
 *   <li>实现标准 {@link DataSource} 接口，可直接替换原有数据源</li>
 *   <li>凭据轮转时创建并校验独立的新连接池代际</li>
 *   <li>原子切换后排空旧代际连接，新借用使用新代际</li>
 *   <li>支持 Builder 模式配置，提供合理默认值</li>
 *   <li>支持传入自定义 BasicDataSource 进行精细配置</li>
 * </ul>
 * 
 * <h2>使用示例</h2>
 * <pre>{@code
 * DataSource dataSource = SsmRotationDbcpDataSource.builder()
 *         .rotationConfig(config)
 *         .maxTotal(20)
 *         .minIdle(5)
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
public class SsmRotationDbcpDataSource extends AbstractSsmRotationDataSource<BasicDataSource> {

    private SsmRotationDbcpDataSource(DynamicSecretRotationDb rotationDb,
                                      PoolGenerationManager<BasicDataSource> generationManager) {
        super(rotationDb, generationManager, "BasicDataSource");
    }

    public static Builder builder() {
        return new Builder();
    }

    // ==================== 高级访问 ====================

    /**
     * 获取底层 DBCP 数据源
     */
    public BasicDataSource getBasicDataSource() {
        return getDelegateDataSource();
    }

    @Override
    protected boolean isDelegateHealthy(BasicDataSource delegateDataSource) {
        return !delegateDataSource.isClosed();
    }

    // ==================== Builder ====================

    /**
     * SsmRotationDbcpDataSource 构建器
     * 
     * <p>提供两种使用方式：</p>
     * <ul>
     *   <li><b>简单模式</b>：通过 Builder 参数配置 DBCP</li>
     *   <li><b>高级模式</b>：传入自定义 BasicDataSource</li>
     * </ul>
     */
    public static class Builder {

        private DynamicSecretRotationConfig rotationConfig;

        // DBCP 连接池参数（可选，提供合理默认值）
        private int maxTotal = 20;
        private int minIdle = 5;
        private int maxIdle = 10;
        private int initialSize = 5;
        private long maxWaitMillis = 60000;
        private long timeBetweenEvictionRunsMillis = 60000;
        private long minEvictableIdleTimeMillis = 300000;
        private long softMinEvictableIdleTimeMillis = 120000;
        private String validationQuery;
        private boolean testWhileIdle = true;
        private boolean testOnBorrow = true;
        private boolean testOnReturn = false;

        /**
         * 扩展属性：用于设置 SDK 未显式暴露的 DBCP 原生参数
         */
        private java.util.Map<String, Object> extraProperties;

        /**
         * 高级模式：用户自定义的 BasicDataSource
         */
        private BasicDataSource customBasicDataSource;

        /** Factory mode for non-JavaBean and connection-level DBCP configuration. */
        private Supplier<BasicDataSource> customBasicDataSourceFactory;

        public Builder rotationConfig(DynamicSecretRotationConfig rotationConfig) {
            this.rotationConfig = rotationConfig;
            return this;
        }

        /**
         * 设置最大连接数，默认 20
         */
        public Builder maxTotal(int maxTotal) {
            this.maxTotal = maxTotal;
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
         * 设置最大空闲连接数，默认 10
         */
        public Builder maxIdle(int maxIdle) {
            this.maxIdle = maxIdle;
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
        public Builder maxWaitMillis(long maxWaitMillis) {
            this.maxWaitMillis = maxWaitMillis;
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
         * 
         * <p>超过此时间的多余空闲连接（超出 minIdle 部分）会被淘汰。</p>
         */
        public Builder minEvictableIdleTimeMillis(long minEvictableIdleTimeMillis) {
            this.minEvictableIdleTimeMillis = minEvictableIdleTimeMillis;
            return this;
        }

        /**
         * 设置 minIdle 以内连接的最小空闲时间（毫秒），默认 120000（2分钟）
         * 
         * <p>与 minEvictableIdleTimeMillis 不同，此参数作用于 minIdle 以内的连接。
         * 当连接空闲超过此时间后，空闲检测线程会对其进行有效性检测（需配合 testWhileIdle=true），
         * 无效连接会被淘汰并重建，从而防止 MySQL wait_timeout 超时导致连接被服务端断开。</p>
         * 
         * <p>建议设置为小于 MySQL wait_timeout 的值（MySQL 默认 wait_timeout=28800秒=8小时）。</p>
         */
        public Builder softMinEvictableIdleTimeMillis(long softMinEvictableIdleTimeMillis) {
            this.softMinEvictableIdleTimeMillis = softMinEvictableIdleTimeMillis;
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
         * 设置获取连接时是否检测有效性，默认 true
         * 
         * <p>开启后，每次从连接池获取连接时会先执行 validationQuery 检测连接有效性。
         * 虽然有少量性能开销，但可以有效避免获取到已被 MySQL 服务端断开的无效连接，
         * 是防止 CommunicationsException 的最后一道防线。</p>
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
         * 设置扩展属性，用于配置 SDK 未显式暴露的 DBCP 原生参数
         *
         * <p>通过此方法可以设置任意 DBCP 支持的参数，无需等待 SDK 升级。
         * 例如：numTestsPerEvictionRun、logAbandoned、removeAbandonedTimeout 等。</p>
         */
        public Builder extraProperties(java.util.Map<String, Object> extraProperties) {
            this.extraProperties = extraProperties;
            return this;
        }

        /**
         * 高级模式：传入自定义的 BasicDataSource
         * 
         * <p>SDK 会复制公开的 JavaBean 属性，并自动设置 url、username、password。
         * 需要保留连接属性或子类配置时，应使用
         * {@link #customBasicDataSourceFactory(Supplier)}。</p>
         */
        public Builder customBasicDataSource(BasicDataSource customBasicDataSource) {
            this.customBasicDataSource = customBasicDataSource;
            return this;
        }

        /**
         * Supplies a new, uninitialized DBCP instance for every connection generation.
         * The supplier must never return the same instance twice. The SDK overwrites
         * only URL and credentials, so connection properties configured by the supplier
         * are preserved without reflective access.
         *
         * @since 1.1.0
         */
        public Builder customBasicDataSourceFactory(Supplier<BasicDataSource> factory) {
            if (factory == null) {
                throw new IllegalArgumentException("factory cannot be null");
            }
            this.customBasicDataSourceFactory = factory;
            return this;
        }

        public SsmRotationDbcpDataSource build() throws SsmRotationException {
            if (rotationConfig == null) {
                throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                        "rotationConfig cannot be null");
            }
            if (customBasicDataSource != null && customBasicDataSourceFactory != null) {
                throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                        "customBasicDataSource and customBasicDataSourceFactory are mutually exclusive");
            }

            DynamicSecretRotationDb rotationDb = new DynamicSecretRotationDb(rotationConfig);
            BasicDataSource initial = null;
            PoolGenerationManager<BasicDataSource> manager = null;
            try {
                final DbcpPoolSource poolSource;
                if (customBasicDataSourceFactory != null) {
                    poolSource = () -> requirePool(customBasicDataSourceFactory.get());
                } else if (customBasicDataSource != null) {
                    poolSource = () -> copyTemplate(customBasicDataSource);
                } else {
                    String defaultValidationQuery = rotationDb.getDefaultValidationQuery();
                    poolSource = () -> createConfiguredDataSource(defaultValidationQuery);
                }

                BasicDataSource template = poolSource.create();
                String candidateValidationQuery = template.getValidationQuery();
                if (candidateValidationQuery == null || candidateValidationQuery.trim().isEmpty()) {
                    candidateValidationQuery = rotationDb.getDefaultValidationQuery();
                }
                final AtomicReference<BasicDataSource> firstPool =
                        new AtomicReference<BasicDataSource>(template);
                final Set<BasicDataSource> issuedPools = Collections.newSetFromMap(
                        new IdentityHashMap<BasicDataSource, Boolean>());
                PoolFactory<BasicDataSource> factory = (snapshot, generationId) -> {
                    BasicDataSource candidate = firstPool.getAndSet(null);
                    if (candidate == null) {
                        candidate = poolSource.create();
                    }
                    synchronized (issuedPools) {
                        if (!issuedPools.add(candidate)) {
                            throw new IllegalStateException(
                                    "BasicDataSource factory must return a new instance for each generation");
                        }
                    }
                    try {
                        return configurePool(rotationDb, candidate, snapshot);
                    } catch (Exception | Error e) {
                        synchronized (issuedPools) {
                            issuedPools.remove(candidate);
                        }
                        closeQuietly(candidate);
                        throw e;
                    }
                };
                DynamicSecretRotationDb.SnapshotState initialState = currentState(rotationDb);
                String initialGeneration = initialState.getGenerationId();
                initial = factory.create(initialState.getSnapshot(), initialGeneration);
                manager = new PoolGenerationManager<BasicDataSource>(initial,
                        initialGeneration, factory, new DbcpLifecycle(issuedPools),
                        candidateValidationQuery, rotationConfig.getValidationTimeoutSeconds(),
                        rotationConfig.getDrainTimeoutMs());
                manager.validateActive();
                log.info("SsmRotationDbcpDataSource initialized, type={}, generation={}",
                        rotationDb.getDatabaseDialect().id(), rotationDb.getCurrentGenerationId());
                return new SsmRotationDbcpDataSource(rotationDb, manager);
            } catch (Exception | Error e) {
                if (manager != null) {
                    manager.close();
                } else if (initial != null) {
                    closeQuietly(initial);
                }
                rotationDb.close();
                if (e instanceof Error) {
                    throw (Error) e;
                }
                throw new SsmRotationException(SsmRotationException.ERROR_CONFIG,
                        "Failed to initialize BasicDataSource: " + e.getMessage(), e);
            }
        }

        private BasicDataSource createConfiguredDataSource() {
            return createConfiguredDataSource(null);
        }

        private BasicDataSource createConfiguredDataSource(String defaultValidationQuery) {
            BasicDataSource candidate = new BasicDataSource();
            candidate.setMaxTotal(maxTotal);
            candidate.setMinIdle(minIdle);
            candidate.setMaxIdle(maxIdle);
            candidate.setInitialSize(initialSize);
            candidate.setMaxWait(Duration.ofMillis(maxWaitMillis));
            candidate.setDurationBetweenEvictionRuns(Duration.ofMillis(timeBetweenEvictionRunsMillis));
            candidate.setMinEvictableIdle(Duration.ofMillis(minEvictableIdleTimeMillis));
            candidate.setSoftMinEvictableIdle(Duration.ofMillis(softMinEvictableIdleTimeMillis));
            candidate.setValidationQuery(isBlank(validationQuery) ? defaultValidationQuery : validationQuery);
            candidate.setTestWhileIdle(testWhileIdle);
            candidate.setTestOnBorrow(testOnBorrow);
            candidate.setTestOnReturn(testOnReturn);
            ExtraPropertiesApplier.apply(candidate, extraProperties);
            return candidate;
        }

        private static void closeQuietly(BasicDataSource dataSource) {
            try {
                dataSource.close();
            } catch (Exception e) {
                log.warn("Could not close BasicDataSource: {}", e.getMessage());
            }
        }

        private static BasicDataSource requirePool(BasicDataSource candidate) {
            if (candidate == null) {
                throw new IllegalStateException("BasicDataSource factory returned null");
            }
            if (candidate.isClosed() || candidate.getConnectionPool() != null) {
                throw new IllegalStateException(
                        "BasicDataSource factory must return an open, uninitialized instance");
            }
            return candidate;
        }

        private static BasicDataSource configurePool(DynamicSecretRotationDb rotationDb,
                                                     BasicDataSource candidate,
                                                     AccountSnapshot snapshot) throws Exception {
            candidate.setUrl(rotationDb.buildJdbcUrl());
            Properties properties = rotationDb.buildConnectionProperties(snapshot.getAccount());
            if (properties == null) {
                properties = legacyProperties(snapshot.getAccount());
            }
            candidate.setUsername(properties.getProperty("user"));
            candidate.setPassword(properties.getProperty("password"));
            properties.remove("user");
            properties.remove("password");
            for (String name : properties.stringPropertyNames()) {
                candidate.addConnectionProperty(name, properties.getProperty(name));
            }
            return candidate;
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

        private static BasicDataSource copyTemplate(BasicDataSource source) throws Exception {
            BasicDataSource target = new BasicDataSource();
            Set<String> excluded = new HashSet<String>(Arrays.asList(
                    "class", "closed", "connection", "connectionPool", "jmxName",
                    "loginTimeout", "logWriter", "numActive", "numIdle", "parentLogger",
                    "password", "registeredJmxName", "url", "username"));
            BeanInfo beanInfo = Introspector.getBeanInfo(BasicDataSource.class, Object.class);
            for (PropertyDescriptor descriptor : beanInfo.getPropertyDescriptors()) {
                Method read = descriptor.getReadMethod();
                Method write = descriptor.getWriteMethod();
                if (excluded.contains(descriptor.getName()) || read == null || write == null
                        || read.getParameterTypes().length != 0
                        || write.getParameterTypes().length != 1
                        || !write.getParameterTypes()[0].isAssignableFrom(read.getReturnType())) {
                    continue;
                }
                try {
                    write.invoke(target, read.invoke(source));
                } catch (InvocationTargetException e) {
                    throw new IllegalStateException("Cannot copy DBCP property " + descriptor.getName(),
                            e.getCause());
                }
            }
            return target;
        }

        private interface DbcpPoolSource {
            BasicDataSource create() throws Exception;
        }
    }

    private static final class DbcpLifecycle implements PoolLifecycle<BasicDataSource> {
        /** Shared with the pool factory; retired pools are removed so they can be garbage collected. */
        private final Set<BasicDataSource> issuedPools;

        private DbcpLifecycle(Set<BasicDataSource> issuedPools) {
            this.issuedPools = issuedPools;
        }

        @Override
        public void beginDrain(BasicDataSource dataSource) throws Exception {
            dataSource.setMinIdle(0);
            dataSource.setMinEvictableIdle(Duration.ZERO);
            dataSource.setSoftMinEvictableIdle(Duration.ZERO);
            dataSource.evict();
        }

        @Override
        public void discard(BasicDataSource dataSource, Connection connection) {
            dataSource.invalidateConnection(connection);
        }

        @Override
        public void close(BasicDataSource dataSource) throws SQLException {
            try {
                dataSource.close();
            } finally {
                synchronized (issuedPools) {
                    issuedPools.remove(dataSource);
                }
            }
        }

        @Override
        public boolean isHealthy(BasicDataSource dataSource) { return !dataSource.isClosed(); }
    }

}
