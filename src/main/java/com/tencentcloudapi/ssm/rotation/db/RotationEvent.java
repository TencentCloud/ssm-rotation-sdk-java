/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

package com.tencentcloudapi.ssm.rotation.db;

/**
 * Rotation event that deliberately excludes usernames and passwords.
 * Generation identifiers are opaque correlation values and must not be interpreted
 * as database account names.
 *
 * @since 1.1.0
 */
public final class RotationEvent {

    private final String secretName;
    private final String databaseType;
    private final String fromGenerationId;
    private final String toGenerationId;
    private final RotationTrigger trigger;
    private final long occurredAtEpochMs;
    private final long durationMs;

    /**
     * Creates a sanitized successful-rotation event.
     *
     * @param secretName SSM secret name
     * @param databaseType canonical database type identifier
     * @param fromGenerationId replaced generation identifier
     * @param toGenerationId published generation identifier
     * @param trigger rotation trigger
     * @param occurredAtEpochMs event timestamp in epoch milliseconds
     * @param durationMs candidate preparation and switch duration in milliseconds
     */
    public RotationEvent(String secretName, String databaseType,
                         String fromGenerationId, String toGenerationId,
                         RotationTrigger trigger, long occurredAtEpochMs, long durationMs) {
        this.secretName = secretName;
        this.databaseType = databaseType;
        this.fromGenerationId = fromGenerationId;
        this.toGenerationId = toGenerationId;
        this.trigger = trigger;
        this.occurredAtEpochMs = occurredAtEpochMs;
        this.durationMs = durationMs;
    }

    /** @return SSM secret name */
    public String getSecretName() { return secretName; }
    /** @return canonical database type identifier */
    public String getDatabaseType() { return databaseType; }
    /** @return replaced generation identifier */
    public String getFromGenerationId() { return fromGenerationId; }
    /** @return published generation identifier */
    public String getToGenerationId() { return toGenerationId; }
    /** @return trigger that initiated the rotation */
    public RotationTrigger getTrigger() { return trigger; }
    /** @return event timestamp in epoch milliseconds */
    public long getOccurredAtEpochMs() { return occurredAtEpochMs; }
    /** @return candidate preparation and switch duration in milliseconds */
    public long getDurationMs() { return durationMs; }
}
