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
package io.github.loadup.realtime.client.dto;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentState;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

/**
 * Projected trade payment.
 *
 * @param paymentId payment id
 * @param orderId order id
 * @param payeeMerchantId payee merchant id
 * @param amountMinor amount in CNY minor units
 * @param currency currency code
 * @param state payment state
 * @param channel payment channel
 * @param accessMode direct or service-provider access mode
 * @param initiatedAt payment acceptance time in the business zone
 * @param succeededAt success time in the business zone
 * @param sourceVersion payment source version
 * @param snapshotAt snapshot time in the business zone
 */
public record TradePaymentDTO(
        @Schema(description = "Payment id") @Size(max = 64) String paymentId,
        @Schema(description = "Order id") @Size(max = 64) String orderId,

        @Schema(description = "Payee merchant id") @Size(max = 64) String payeeMerchantId,

        @Schema(description = "Amount minor") long amountMinor,

        @Schema(description = "Currency") @Size(max = 64) @Pattern(regexp = "CNY") String currency,

        @Schema(description = "State") PaymentState state,
        @Schema(description = "Channel") PaymentBrand channel,
        @Schema(description = "Access mode") AccessMode accessMode,

        @Schema(description = "Original payment acceptance time")
        OffsetDateTime initiatedAt,

        @Schema(description = "Succeeded at") OffsetDateTime succeededAt,
        @Schema(description = "Source version") long sourceVersion,
        @Schema(description = "Snapshot at") OffsetDateTime snapshotAt) {
    public TradePaymentDTO {
        if (initiatedAt != null) {
            initiatedAt = initiatedAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
        if (succeededAt != null) {
            succeededAt = succeededAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
        if (snapshotAt != null) {
            snapshotAt = snapshotAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
