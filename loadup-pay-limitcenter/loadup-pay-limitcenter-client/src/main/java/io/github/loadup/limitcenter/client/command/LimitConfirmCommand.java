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

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

/**
 * Confirms a collected payment against its limit reservation.
 *
 * @param operationId operation id
 * @param paymentId payment id
 * @param paymentVersion authoritative payment version
 * @param businessEventId business event id
 * @param successEvidenceId payment success evidence id
 * @param amountMinor collected amount in CNY minor units
 * @param currency currency code
 * @param succeededAt payment success time in the business zone
 * @param financialEvidence optional signed financial evidence
 */
public record LimitConfirmCommand(
        @Schema(description = "Operation id") @NotBlank @Size(max = 64) String operationId,

        @Schema(description = "Payment id") @NotBlank @Size(max = 64) String paymentId,

        @Schema(description = "Payment version") @Positive long paymentVersion,

        @Schema(description = "Business event id") @NotBlank @Size(max = 64) String businessEventId,

        @Schema(description = "Success evidence id") @NotBlank @Size(max = 64) String successEvidenceId,

        @Schema(description = "Amount minor") @Positive long amountMinor,

        @Schema(description = "Currency") @NotBlank @Size(max = 64) @Pattern(regexp = "CNY") String currency,

        @Schema(description = "Succeeded at") @NotNull OffsetDateTime succeededAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) PaymentFinancialEvidence financialEvidence) {
    public LimitConfirmCommand {
        if (succeededAt != null) {
            succeededAt = succeededAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
