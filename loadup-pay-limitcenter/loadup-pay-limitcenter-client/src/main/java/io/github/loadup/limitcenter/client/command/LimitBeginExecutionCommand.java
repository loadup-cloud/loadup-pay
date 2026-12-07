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
package io.github.loadup.limitcenter.client.command;

import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Requests an execution permit for one attempt of a reserved operation.
 *
 * @param operationId operation id
 * @param attemptId attempt id receiving the permit
 * @param requestKey idempotency key
 * @param previousAttemptEvidenceId verified previous attempt evidence; absent for the first attempt
 */
public record LimitBeginExecutionCommand(
        @Schema(description = "Operation id") @NotBlank @Size(max = 64) String operationId,

        @Schema(description = "Attempt id") @NotBlank @Size(max = 64) String attemptId,

        @Schema(description = "Request key") @NotBlank @Size(max = 128) String requestKey,

        @Schema(description = "Previous attempt evidence id") @Size(max = 64) String previousAttemptEvidenceId) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
