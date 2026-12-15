/*
 * Copyright (c) 2017-2026 Tencent. All Rights Reserved.
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

package com.tencentcloudapi.ssm.rotation.db;

/**
 * Receives sanitized successful-rotation events.
 *
 * <p>Callbacks must return promptly and must not attempt to read or cache database
 * credentials. Runtime exceptions are isolated from the rotation state transition.</p>
 *
 * @since 1.1.0
 */
@FunctionalInterface
public interface RotationListener {
    /**
     * Handles a successful active-generation switch.
     *
     * @param event sanitized rotation event
     */
    void onRotated(RotationEvent event);
}
