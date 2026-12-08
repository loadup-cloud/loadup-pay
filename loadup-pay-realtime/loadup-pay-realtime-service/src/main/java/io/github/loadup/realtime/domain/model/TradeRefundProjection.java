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
import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_STATE;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentAmounts;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Set;

/**
 * Projected refund.
 *
 * @param refundId refund id
 * @param refundRequestId refund request id
 * @param paymentId payment id the refund belongs to
 * @param orderId order id
 * @param payeeMerchantId payee merchant id
 * @param amount refund amount
 * @param state refund state
 * @param refundCreatedAt time the refund was created
 * @param succeededAt time the refund succeeded, when applicable
 * @param source source version of the projection
 * @param snapshotAt time of the source snapshot
 */
public record TradeRefundProjection(
        String refundId,
        String refundRequestId,
        String paymentId,
        String orderId,
        String payeeMerchantId,
        Money amount,
        String state,
        LocalDateTime refundCreatedAt,
        LocalDateTime succeededAt,
        SourceVersion source,
        LocalDateTime snapshotAt) {
    public TradeRefundProjection {
        DomainChecks.id(refundId);
        DomainChecks.id(refundRequestId);
        DomainChecks.id(paymentId);
        DomainChecks.id(orderId);
        DomainChecks.id(payeeMerchantId);
        PaymentAmounts.cnyAmount(amount);
        Objects.requireNonNull(source);
        Objects.requireNonNull(snapshotAt);
        Objects.requireNonNull(refundCreatedAt);
        require("SUCCEEDED".equals(state) == (succeededAt != null), INVALID_STATE);
        require(
                amount.getCent() > 0
                        && state != null
                        && Set.of("INIT", "PROCESSING", "UNKNOWN", "SUCCEEDED", "FAILED")
                                .contains(state),
                INVALID_ARGUMENT);
        require(
                refundId.equals(source.aggregateId())
                        && "acquire".equals(source.producer())
                        && "RefundOrder".equals(source.aggregateType()),
                INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
