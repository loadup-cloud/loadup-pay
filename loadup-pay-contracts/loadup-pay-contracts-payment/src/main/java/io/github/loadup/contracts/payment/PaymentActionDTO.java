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
package io.github.loadup.contracts.payment;

import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import java.time.OffsetDateTime;

/**
 * Cashier action returned with a payment execution.
 *
 * @param type action the cashier must perform
 * @param expiresAt action expiry in the business zone, or {@code null} when it does not expire
 * @param data action-specific payload matching {@code type}; hidden from diagnostics
 */
public record PaymentActionDTO(
        @Schema(description = "Type") PaymentActionType type,
        @Schema(description = "Expires at") OffsetDateTime expiresAt,

        @Schema(description = "Data") @Valid @DiagnosticHidden
        PaymentActionDataDTO data) {
    public PaymentActionDTO {
        if (expiresAt != null) {
            expiresAt = expiresAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
