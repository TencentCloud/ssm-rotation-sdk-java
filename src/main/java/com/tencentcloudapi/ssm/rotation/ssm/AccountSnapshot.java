/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */

package com.tencentcloudapi.ssm.rotation.ssm;

/**
 * Immutable SSM account snapshot, including the actual secret version returned by SSM.
 *
 * <p>The SDK requests only {@code SSM_Current}. The returned account is defensively
 * copied so a caller cannot mutate the active generation's stored credentials.</p>
 *
 * @since 1.1.0
 */
public final class AccountSnapshot {

    private final String versionId;
    private final DbAccount account;
    private final long fetchedAtEpochMs;

    /**
     * Creates an immutable current-account snapshot.
     *
     * @param versionId actual SSM version identifier, when provided by the service
     * @param account parsed database account
     * @param fetchedAtEpochMs fetch timestamp in epoch milliseconds
     */
    public AccountSnapshot(String versionId, DbAccount account, long fetchedAtEpochMs) {
        if (account == null) {
            throw new IllegalArgumentException("account cannot be null");
        }
        this.versionId = versionId;
        this.account = copy(account);
        this.fetchedAtEpochMs = fetchedAtEpochMs;
    }

    /** @return actual SSM version identifier, or {@code null} when unavailable */
    public String getVersionId() {
        return versionId;
    }

    /** @return a defensive copy of the database account */
    public DbAccount getAccount() {
        return copy(account);
    }

    /** @return fetch timestamp in epoch milliseconds */
    public long getFetchedAtEpochMs() {
        return fetchedAtEpochMs;
    }

    private static DbAccount copy(DbAccount account) {
        return new DbAccount(account.getUserName(), account.getPassword());
    }
}
