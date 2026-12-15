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

package com.tencentcloudapi.ssm.rotation.db;

import com.tencentcloudapi.ssm.rotation.db.pool.PoolGenerationManager;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;

/**
 * SSM 轮转 DataSource 的公共基类
 *
 * <p>封装公共行为：DataSource 方法委托、健康检查、监听器解绑和资源关闭。</p>
 *
 * @param <T> 底层连接池类型
 * @since 1.0.0
 */
public abstract class AbstractSsmRotationDataSource<T extends DataSource> implements DataSource, AutoCloseable {

    private final org.slf4j.Logger log = LoggerFactory.getLogger(getClass());

    private final DynamicSecretRotationDb rotationDb;
    private final T delegateDataSource;
    private final CredentialChangeListener credentialChangeListener;
    private final PoolGenerationManager<T> generationManager;
    private final CredentialRotationHandler rotationHandler;
    private final String delegateName;

    protected AbstractSsmRotationDataSource(DynamicSecretRotationDb rotationDb,
                                            T delegateDataSource,
                                            CredentialChangeListener credentialChangeListener,
                                            String delegateName) {
        this.rotationDb = rotationDb;
        this.delegateDataSource = delegateDataSource;
        this.credentialChangeListener = credentialChangeListener;
        this.generationManager = null;
        this.rotationHandler = null;
        this.delegateName = delegateName;
    }

    protected AbstractSsmRotationDataSource(DynamicSecretRotationDb rotationDb,
                                            PoolGenerationManager<T> generationManager,
                                            String delegateName) {
        this.rotationDb = rotationDb;
        this.delegateDataSource = generationManager.getActivePool();
        this.credentialChangeListener = null;
        this.generationManager = generationManager;
        this.rotationHandler = generationManager;
        this.delegateName = delegateName;
        rotationDb.addCredentialRotationHandler(generationManager, generationManager.getActiveGenerationId());
    }

    @Override
    public Connection getConnection() throws SQLException {
        String failedGenerationId = rotationDb.getCurrentGenerationId();
        try {
            return dataSource().getConnection();
        } catch (SQLException e) {
            if (generationManager == null || !rotationDb.isAuthenticationFailure(e)) {
                throw e;
            }
            rotationDb.refreshOnAuthenticationFailure(e, failedGenerationId);
            return dataSource().getConnection();
        }
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return dataSource().getConnection(username, password);
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return dataSource().getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        dataSource().setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        dataSource().setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return dataSource().getLoginTimeout();
    }

    @Override
    public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return dataSource().getParentLogger();
    }

    @Override
    public <K> K unwrap(Class<K> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        return dataSource().unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || dataSource().isWrapperFor(iface);
    }

    public boolean isHealthy() {
        return rotationDb.isHealthy() && (generationManager != null
                ? generationManager.isHealthy() : isDelegateHealthy(delegateDataSource));
    }

    public DynamicSecretRotationDb.HealthCheckResult getHealthCheckResult() {
        return rotationDb.getHealthCheckResult();
    }

    public DynamicSecretRotationDb getRotationDb() {
        return rotationDb;
    }

    protected T getDelegateDataSource() {
        return generationManager == null ? delegateDataSource : generationManager.getActivePool();
    }

    private DataSource dataSource() {
        return generationManager == null ? delegateDataSource : generationManager;
    }

    protected boolean isDelegateHealthy(T delegateDataSource) {
        return true;
    }

    @Override
    public void close() {
        log.info("Closing {}...", getClass().getSimpleName());

        if (credentialChangeListener != null) {
            rotationDb.removeCredentialChangeListener(credentialChangeListener);
        }

        if (rotationHandler != null) {
            rotationDb.removeCredentialRotationHandler(rotationHandler);
        }

        try {
            if (generationManager != null) {
                generationManager.close();
            } else {
                closeDelegate(delegateDataSource);
            }
            log.info("{} closed", delegateName);
        } catch (Exception e) {
            log.warn("Error closing {}: {}", delegateName, e.getMessage(), e);
        }

        try {
            rotationDb.close();
            log.info("DynamicSecretRotationDb closed");
        } catch (Exception e) {
            log.warn("Error closing DynamicSecretRotationDb: {}", e.getMessage(), e);
        }

        log.info("{} closed", getClass().getSimpleName());
    }

    protected void closeDelegate(T delegateDataSource) throws Exception {
        if (delegateDataSource instanceof AutoCloseable) {
            ((AutoCloseable) delegateDataSource).close();
        }
    }
}
