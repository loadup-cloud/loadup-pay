/*
 * Copyright (C) 2026 LoadUp Cloud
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
package io.github.loadup.contracts.payment.limit;

import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/**
 * Permit that marks one attempt as the exclusive executor of a payment operation.
 *
 * @param operationId operation id
 * @param paymentId payment id
 * @param attemptId attempt granted the permit
 * @param executionEpoch execution epoch the permit belongs to
 * @param permit opaque permit value; hidden from diagnostics
 */
public record LimitExecutionPermitDTO(
        @Schema(description = "Operation id") @Size(max = 64) String operationId,

        @Schema(description = "Payment id") @Size(max = 64) String paymentId,
        @Schema(description = "Attempt id") @Size(max = 64) String attemptId,
        @Schema(description = "Execution epoch") long executionEpoch,

        @Schema(description = "Permit") @Size(max = 64) @DiagnosticHidden
        String permit) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
