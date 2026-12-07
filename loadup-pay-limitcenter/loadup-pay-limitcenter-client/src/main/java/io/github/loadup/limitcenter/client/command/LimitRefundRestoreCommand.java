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
import io.github.loadup.contracts.event.payment.RefundFinancialEvidence;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Restores refund capacity after a successful refund.
 *
 * @param operationId operation id
 * @param paymentId payment id
 * @param refundId refund id
 * @param refundVersion authoritative refund version
 * @param businessEventId business event id
 * @param refundAmountMinor refunded amount in CNY minor units
 * @param cumulativePaymentRefundedMinor cumulative refunded amount for the payment
 * @param currency currency code
 * @param refundEvidenceId refund evidence id
 * @param financialEvidence optional signed refund evidence
 */
public record LimitRefundRestoreCommand(
        @Schema(description = "Operation id") @NotBlank @Size(max = 64) String operationId,

        @Schema(description = "Payment id") @NotBlank @Size(max = 64) String paymentId,

        @Schema(description = "Refund id") @NotBlank @Size(max = 64) String refundId,

        @Schema(description = "Refund version") @Positive long refundVersion,

        @Schema(description = "Business event id") @NotBlank @Size(max = 64) String businessEventId,

        @Schema(description = "Refund amount minor") @Positive long refundAmountMinor,

        @Schema(description = "Cumulative payment refunded minor") @Positive long cumulativePaymentRefundedMinor,

        @Schema(description = "Currency") @NotBlank @Size(max = 64) @Pattern(regexp = "CNY") String currency,

        @Schema(description = "Refund evidence id") @NotBlank @Size(max = 64) String refundEvidenceId,

        @JsonInclude(JsonInclude.Include.NON_NULL) RefundFinancialEvidence financialEvidence) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
