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
package io.github.loadup.payment.app.model;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentAmounts;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Immutable facts of one refund used to build snapshot events.
 *
 * @param refundId refund id
 * @param refundRequestId refund request id
 * @param paymentId payment id
 * @param orderId order id
 * @param payeeMerchantId payee merchant id
 * @param amount refund amount in CNY
 * @param state refund state
 * @param refundCreatedAt refund creation time in the business zone
 * @param sourceUpdatedAt source update time in the business zone
 * @param succeededAt success time in the business zone
 * @param sourceVersion source version
 */
public record RefundSnapshotFacts(
        String refundId,
        String refundRequestId,
        String paymentId,
        String orderId,
        String payeeMerchantId,
        Money amount,
        String state,
        LocalDateTime refundCreatedAt,
        LocalDateTime sourceUpdatedAt,
        LocalDateTime succeededAt,
        long sourceVersion) {
    public RefundSnapshotFacts {
        DomainChecks.id(refundId);
        DomainChecks.id(refundRequestId);
        DomainChecks.id(paymentId);
        DomainChecks.id(orderId);
        DomainChecks.id(payeeMerchantId);
        PaymentAmounts.cnyAmount(amount);
        DomainChecks.text(state, 24);
        Objects.requireNonNull(refundCreatedAt);
        Objects.requireNonNull(sourceUpdatedAt);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
