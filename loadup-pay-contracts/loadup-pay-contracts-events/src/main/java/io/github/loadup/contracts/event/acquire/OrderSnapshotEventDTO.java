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
package io.github.loadup.contracts.event.acquire;

import static io.github.loadup.commons.error.DomainViolation.Reason.CONFLICT;
import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_STATE;
import static io.github.loadup.commons.error.DomainViolation.require;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.event.BusinessEventTypes;
import io.github.loadup.contracts.event.FrozenEventTypes;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.Objects;

/** Complete source-owned snapshot; no synchronous source lookup is required by realtime. */
public record OrderSnapshotEventDTO(
        @Schema(description = "Order id") String orderId,
        @Schema(description = "Payee merchant id") String payeeMerchantId,
        @Schema(description = "Merchant order number") String merchantOrderNo,

        @Schema(description = "Fixed order amount in minor units")
        long amountMinor,

        @Schema(description = "Currency") String currency,
        @Schema(description = "Gross successful amount") long paidAmountMinor,
        @Schema(description = "Held payment amount") long paymentReservedMinor,
        @Schema(description = "Order lifecycle state") AcquireOrderState state,

        @Schema(description = "Original order creation time")
        OffsetDateTime orderCreatedAt,

        @Schema(description = "Source update time") OffsetDateTime sourceUpdatedAt,
        @Schema(description = "Source aggregate version") long sourceVersion,
        @JsonInclude(JsonInclude.Include.NON_NULL) String storeId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String storeCode,
        @JsonInclude(JsonInclude.Include.NON_NULL) String storeName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String merchantCode,
        @JsonInclude(JsonInclude.Include.NON_NULL) String merchantName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String routingProfileRef) {
    public OrderSnapshotEventDTO {

        DomainChecks.id(orderId);
        DomainChecks.id(payeeMerchantId);
        DomainChecks.text(merchantOrderNo, 64);
        PaymentAmounts.cnyAmount(amountMinor, currency);
        require(
                amountMinor > 0
                        && paidAmountMinor >= 0
                        && paymentReservedMinor >= 0
                        && paidAmountMinor <= amountMinor
                        && paymentReservedMinor <= amountMinor - paidAmountMinor
                        && sourceVersion >= 0
                        && state != null,
                INVALID_ARGUMENT);
        require(
                (state == AcquireOrderState.PAID) == (paidAmountMinor == amountMinor)
                        && (state != AcquireOrderState.CLOSED || paymentReservedMinor == 0),
                INVALID_STATE);
        Objects.requireNonNull(orderCreatedAt);
        Objects.requireNonNull(sourceUpdatedAt);
        require(!sourceUpdatedAt.isBefore(orderCreatedAt), INVALID_ARGUMENT);
        orderCreatedAt = BusinessTime.normalize(orderCreatedAt);
        sourceUpdatedAt = BusinessTime.normalize(sourceUpdatedAt);
    }

    public void requireEnvelope(EventEnvelope<?> envelope) {
        require(equals(envelope.data()), CONFLICT);
        FrozenEventTypes.requireSource(
                envelope,
                BusinessEventTypes.ORDER_SNAPSHOT,
                "acquire",
                orderId,
                sourceVersion,
                "pay.acquire.snapshot.realtime.v1");
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
