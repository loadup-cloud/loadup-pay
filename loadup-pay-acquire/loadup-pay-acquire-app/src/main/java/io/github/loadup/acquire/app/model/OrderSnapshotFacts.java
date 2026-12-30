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
package io.github.loadup.acquire.app.model;

import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentAmounts;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Actual persisted header metadata, including original audit creation time, read inside the order
 * transaction.
 */
/**
 * Current order facts read from the order source.
 *
 * @param orderId order id
 * @param payeeMerchantId payee merchant id
 * @param merchantOrderNo merchant-assigned order number
 * @param amount total order amount
 * @param paidMinor paid amount in minor units
 * @param reservedMinor amount reserved by pending payments in minor units
 * @param state order state
 * @param orderCreatedAt time the order was created
 * @param sourceUpdatedAt time the source record was last updated
 * @param sourceVersion source record version
 */
public record OrderSnapshotFacts(
        String orderId,
        String payeeMerchantId,
        String merchantOrderNo,
        Money amount,
        long paidMinor,
        long reservedMinor,
        String state,
        LocalDateTime orderCreatedAt,
        LocalDateTime sourceUpdatedAt,
        long sourceVersion,
        String storeId,
        String storeCode,
        String storeName,
        String merchantCode,
        String merchantName,
        String routingProfileRef) {
    public OrderSnapshotFacts {
        DomainChecks.id(orderId);
        DomainChecks.id(payeeMerchantId);
        DomainChecks.text(merchantOrderNo, 64);
        PaymentAmounts.cnyAmount(amount);
        Objects.requireNonNull(orderCreatedAt);
        Objects.requireNonNull(sourceUpdatedAt);
        DomainViolation.require(
                amount.getCent() > 0
                        && sourceVersion >= 0
                        && paidMinor >= 0
                        && reservedMinor >= 0
                        && paidMinor <= amount.getCent()
                        && reservedMinor <= amount.getCent() - paidMinor,
                DomainViolation.Reason.INVALID_ARGUMENT);
        DomainChecks.text(state, 24);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
