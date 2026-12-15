/* Copyright (c) 2017-2026 Tencent. All Rights Reserved. */
package com.tencentcloudapi.ssm.rotation.config;

import lombok.Builder;
import lombok.Getter;

/**
 * Rotation polling, candidate validation, and previous-generation draining policy.
 *
 * <p>All values are expressed in milliseconds. Candidate validation must succeed
 * before the active generation changes.</p>
 *
 * @since 1.1.0
 */
@Getter
@Builder
public final class RotationPolicy {
    /** SSM current-version polling interval; defaults to 10 seconds. */
    @Builder.Default
    private final long watchIntervalMs = 10000L;

    /** Candidate connection validation timeout; defaults to 5 seconds. */
    @Builder.Default
    private final long validationTimeoutMs = 5000L;

    /** Maximum wait before a previous pool generation is force-closed; defaults to 30 seconds. */
    @Builder.Default
    private final long drainTimeoutMs = 30000L;
}
