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
import io.github.loadup.commons.time.BusinessTime;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

/**
 * Reserves merchant limit quota for one payment intent.
 *
 * @param operationId operation id
 * @param paymentId payment id
 * @param orderId order id
 * @param payeeMerchantId payee merchant id
 * @param amountMinor amount in CNY minor units
 * @param currency currency code
 * @param initiatedAt initiation time in the business zone
 * @param policyId id of the policy to apply
 * @param policyVersion version of that policy
 * @param policyHash frozen policy SHA-256
 * @param requestDigest SHA-256 of the original payment intent
 */
/**
 * Request to reserve limit for a payment.
 *
 * @param operationId operation id
 * @param paymentId payment id
 * @param orderId order id
 * @param payeeMerchantId payee merchant id
 * @param amountMinor amount in minor units
 * @param currency ISO 4217 currency code
 * @param initiatedAt time the payment was initiated
 * @param policyId limit policy id
 * @param policyVersion limit policy version
 * @param policyHash frozen policy SHA-256
 * @param requestDigest original payment intent SHA-256
 */
public record LimitReserveCommand(
        @Schema(description = "Operation id") @NotBlank @Size(max = 64) String operationId,

        @Schema(description = "Payment id") @NotBlank @Size(max = 64) String paymentId,

        @Schema(description = "Order id") @NotBlank @Size(max = 64) String orderId,

        @Schema(description = "Payee merchant id") @NotBlank @Size(max = 64) String payeeMerchantId,

        @Schema(description = "Amount minor") @Positive long amountMinor,

        @Schema(description = "Currency") @NotBlank @Size(max = 64) @Pattern(regexp = "CNY") String currency,

        @Schema(description = "Initiated at") @NotNull OffsetDateTime initiatedAt,

        @Schema(description = "Policy id") @NotBlank @Size(max = 64) String policyId,

        @Schema(description = "Policy version") @Positive int policyVersion,

        @Schema(description = "Frozen policy SHA-256") @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String policyHash,

        @Schema(description = "Original payment intent SHA-256") @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String requestDigest) {
    public LimitReserveCommand {
        if (initiatedAt != null) {
            initiatedAt = initiatedAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
