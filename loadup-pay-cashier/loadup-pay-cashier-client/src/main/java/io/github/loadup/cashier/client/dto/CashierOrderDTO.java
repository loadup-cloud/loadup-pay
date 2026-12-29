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
package io.github.loadup.cashier.client.dto;

import io.github.loadup.cashier.client.enums.PaymentProgress;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Session-safe cashier view of an order and its frozen payment limits.
 *
 * @param orderId order id
 * @param merchantDisplayName merchant display name
 * @param subject order subject
 * @param currency currency code
 * @param amountMinor total order amount in CNY minor units
 * @param paidAmountMinor successfully collected amount
 * @param paymentReservedMinor amount reserved by open payments
 * @param availableToPayMinor amount that may be paid now
 * @param minimumPaymentMinor frozen minimum amount for one payment
 * @param maximumPaymentMinor frozen maximum amount for one payment
 * @param allowExactRemainderBelowMin whether the exact remainder may be below the minimum
 * @param remainingPaymentCount remaining successful-or-reserved slots; {@code null} when unlimited
 * @param state order state
 * @param progress payment progress band
 * @param choices payment choices offered to the payer; never {@code null}
 * @param themeCode checkout theme code
 * @param singleOptionAutoLaunch whether a unique executable choice may launch after explicit confirmation
 * @param sessionExpiresAt session expiry in the business zone
 */
public record CashierOrderDTO(
        @Schema(description = "Order id") @Size(max = 64) String orderId,

        @Schema(description = "Merchant display name") @Size(max = 64) String merchantDisplayName,

        @Schema(description = "Subject") @Size(max = 200) String subject,

        @Schema(description = "Currency") @Size(max = 64) @Pattern(regexp = "CNY") String currency,

        @Schema(description = "Amount minor") long amountMinor,
        @Schema(description = "Paid amount minor") long paidAmountMinor,
        @Schema(description = "Payment reserved minor") long paymentReservedMinor,
        @Schema(description = "Available to pay minor") long availableToPayMinor,

        @Schema(description = "Frozen minimum amount for one payment")
        long minimumPaymentMinor,

        @Schema(description = "Frozen maximum amount for one payment")
        long maximumPaymentMinor,

        @Schema(description = "Whether the exact remainder may be below the minimum")
        boolean allowExactRemainderBelowMin,

        @Schema(description = "Remaining successful-or-reserved payment slots; absent when unlimited")
        Integer remainingPaymentCount,

        @Schema(description = "State") AcquireOrderState state,
        @Schema(description = "Progress") PaymentProgress progress,
        @Schema(description = "Choices") List<@Valid PaymentChoiceDTO> choices,

        @Schema(description = "Checkout theme code") @Pattern(regexp = "DEFAULT|COMPACT") String themeCode,

        @Schema(description = "Whether a single executable option may auto launch after explicit confirmation")
        boolean singleOptionAutoLaunch,

        @Schema(description = "Session expires at") OffsetDateTime sessionExpiresAt) {
    public CashierOrderDTO {
        choices = choices == null ? List.of() : List.copyOf(choices);
        sessionExpiresAt = BusinessTime.normalize(sessionExpiresAt);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
