/* Copyright (c) 2017-2026 Tencent. All Rights Reserved. */
package com.tencentcloudapi.ssm.rotation.db.pool;

import com.tencentcloudapi.ssm.rotation.ssm.AccountSnapshot;

import javax.sql.DataSource;

/** Creates an isolated physical connection-pool generation. */
@FunctionalInterface
public interface PoolFactory<T extends DataSource> {
    T create(AccountSnapshot snapshot, String generationId) throws Exception;
}
