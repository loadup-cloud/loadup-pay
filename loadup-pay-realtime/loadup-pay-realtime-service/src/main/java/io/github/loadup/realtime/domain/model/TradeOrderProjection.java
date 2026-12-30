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
package io.github.loadup.realtime.domain.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentAmounts;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Set;

/**
 * Projected order header.
 *
 * @param orderId order id
 * @param payeeMerchantId payee merchant id
 * @param merchantOrderNo merchant order number
 * @param amount total order amount
 * @param paidMinor gross paid amount in minor units
 * @param reservedMinor held payment amount in minor units
 * @param state order state
 * @param orderCreatedAt time the order was created
 * @param sourceUpdatedAt time the source record was last updated
 * @param source source version of the projection
 * @param snapshotAt time of the source snapshot
 */
public record TradeOrderProjection(
        String orderId,
        String payeeMerchantId,
        String merchantOrderNo,
        Money amount,
        long paidMinor,
        long reservedMinor,
        String state,
        LocalDateTime orderCreatedAt,
        LocalDateTime sourceUpdatedAt,
        SourceVersion source,
        LocalDateTime snapshotAt,
        String storeId,
        String storeCode,
        String storeName,
        String merchantCode,
        String merchantName,
        String routingProfileRef) {
    public TradeOrderProjection {
        DomainChecks.id(orderId);
        DomainChecks.id(payeeMerchantId);
        DomainChecks.text(merchantOrderNo, 64);
        PaymentAmounts.cnyAmount(amount);
        Objects.requireNonNull(source);
        Objects.requireNonNull(snapshotAt);
        Objects.requireNonNull(orderCreatedAt);
        Objects.requireNonNull(sourceUpdatedAt);
        require(!sourceUpdatedAt.isBefore(orderCreatedAt), INVALID_ARGUMENT);
        require(
                paidMinor >= 0
                        && reservedMinor >= 0
                        && paidMinor <= amount.getCent()
                        && reservedMinor <= amount.getCent() - paidMinor
                        && orderId.equals(source.aggregateId())
                        && "acquire".equals(source.producer())
                        && "AcquireOrder".equals(source.aggregateType()),
                INVALID_ARGUMENT);
        require(
                amount.getCent() > 0
                        && state != null
                        && Set.of("INIT", "PENDING", "CLOSING", "PAID", "CLOSED")
                                .contains(state),
                INVALID_ARGUMENT);
        require(
                "PAID".equals(state) == (paidMinor == amount.getCent())
                        && (!"CLOSED".equals(state) || reservedMinor == 0),
                INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
