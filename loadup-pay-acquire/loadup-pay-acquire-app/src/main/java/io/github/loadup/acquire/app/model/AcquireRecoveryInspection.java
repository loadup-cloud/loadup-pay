/*
 * Copyright (C) 2025-2026 LoadUp Cloud
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.loadup.acquire.app.model;

import io.github.loadup.acquire.client.enums.AcquireRecoveryKind;
import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.components.task.TaskExecution;

/**
 * Bounded operational projection; contains neither native errors nor financial request payloads.
 */
/**
 * Inspection result for a single acquire recovery subject.
 *
 * @param kind kind of recovery subject
 * @param subjectId identifier of the recovery subject
 * @param generation retry generation of the subject
 * @param orderId related order id
 * @param task current task execution state
 * @param businessCurrent whether the subject still matches current business state
 * @param retryable whether another recovery attempt may make progress
 */
public record AcquireRecoveryInspection(
        AcquireRecoveryKind kind,
        String subjectId,
        long generation,
        String orderId,
        @DiagnosticHidden TaskExecution task,
        boolean businessCurrent,
        boolean retryable) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
