/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

package com.tencentcloudapi.ssm.rotation.db;

import com.tencentcloudapi.ssm.rotation.ssm.AccountSnapshot;

/**
 * Synchronous prepare-and-switch hook used by managed connection pools.
 * Throwing leaves the current generation unchanged.
 *
 * @since 1.1.0
 */
@FunctionalInterface
public interface CredentialRotationHandler {
    void prepareAndSwitch(AccountSnapshot current, AccountSnapshot candidate,
                          String currentGenerationId, String candidateGenerationId) throws Exception;
}
