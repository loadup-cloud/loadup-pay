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
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

/** Merchant-visible refund request facts from Acquire. */
public record TradeRefundRequestDTO(
        @Schema(description = "Refund request id") String refundRequestId,
        @Schema(description = "Order id") String orderId,
        @Schema(description = "Payee merchant id") String payeeMerchantId,
        @Schema(description = "Merchant refund number") String merchantRefundNo,
        @Schema(description = "Amount minor") long amountMinor,
        @Schema(description = "Currency") String currency,
        @Schema(description = "Refund request state") String state,
        @Schema(description = "Succeeded amount minor") long succeededMinor,
        @Schema(description = "Failed amount minor") long failedMinor,
        @Schema(description = "Unknown child refund count") int unknownCount,
        @Schema(description = "Created at") OffsetDateTime refundCreatedAt,
        @Schema(description = "Acquire source version") long sourceVersion,
        @Schema(description = "Snapshot at") OffsetDateTime snapshotAt) {
    public TradeRefundRequestDTO {
        if (refundCreatedAt != null) {
            refundCreatedAt =
                    refundCreatedAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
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
