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
package io.github.loadup.payment.client.command;

import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Persists a new fixed channel attempt for an accepted payment.
 *
 * <p>The returned execution describes the attempt only; it does not establish channel submission or
 * collection.
 *
 * @param paymentId payment id
 * @param requestKey idempotency key
 * @param choice channel and method for this attempt
 * @param preparedInputRef prepared input reference; hidden from diagnostics
 * @param previousAttemptEvidenceId verified previous attempt evidence; absent for the first attempt
 */
public record PaymentAttemptStartCommand(
        @Schema(description = "Payment id") @NotBlank @Size(max = 64) String paymentId,

        @Schema(description = "Request key") @NotBlank @Size(max = 128) String requestKey,

        @Schema(description = "Choice") @NotNull @Valid PaymentChoiceDTO choice,

        @Schema(description = "Prepared input ref") @Size(max = 64) @DiagnosticHidden
        String preparedInputRef,

        @Schema(description = "Verified previous attempt evidence id; absent for the first attempt") @Size(max = 64) String previousAttemptEvidenceId) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
