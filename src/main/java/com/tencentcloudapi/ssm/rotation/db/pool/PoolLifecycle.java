/* Copyright (c) 2017-2026 Tencent. All Rights Reserved. */
package com.tencentcloudapi.ssm.rotation.db.pool;

import javax.sql.DataSource;
import java.sql.Connection;

/** Pool-specific draining and destruction operations. */
public interface PoolLifecycle<T extends DataSource> {
    void beginDrain(T dataSource) throws Exception;

    void discard(T dataSource, Connection connection) throws Exception;

    void close(T dataSource) throws Exception;

    boolean isHealthy(T dataSource);
}
