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
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentTimes;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Set;

/**
 * Projected payment.
 *
 * @param paymentId payment id
 * @param orderId order id
 * @param payeeMerchantId payee merchant id
 * @param amount payment amount
 * @param state payment state
 * @param channel payment channel
 * @param accessMode channel access mode
 * @param initiatedAt time the payment was initiated
 * @param succeededAt time the payment succeeded, when applicable
 * @param source source version of the projection
 * @param snapshotAt time of the source snapshot
 */
public record TradePaymentProjection(
        String paymentId,
        String orderId,
        String payeeMerchantId,
        Money amount,
        String state,
        PaymentBrand channel,
        AccessMode accessMode,
        LocalDateTime initiatedAt,
        LocalDateTime succeededAt,
        SourceVersion source,
        LocalDateTime snapshotAt,
        String bindingRevisionId) {
    public TradePaymentProjection {
        DomainChecks.id(paymentId);
        DomainChecks.id(orderId);
        DomainChecks.id(payeeMerchantId);
        PaymentAmounts.cnyAmount(amount);
        Objects.requireNonNull(source);
        Objects.requireNonNull(snapshotAt);
        Objects.requireNonNull(initiatedAt);
        require("SUCCEEDED".equals(state) == (succeededAt != null), INVALID_STATE);
        if (succeededAt != null) {
            require(
                    PaymentTimes.successWithinAcceptance(
                            BusinessTime.external(initiatedAt), BusinessTime.external(succeededAt)),
                    INVALID_ARGUMENT);
        }
        require(
                amount.getCent() > 0
                        && state != null
                        && Set.of("INIT", "PROCESSING", "UNKNOWN", "CLOSING", "SUCCEEDED", "FAILED", "CLOSED")
                                .contains(state),
                INVALID_ARGUMENT);
        require((channel == null) == (accessMode == null), INVALID_ARGUMENT);
        require(
                paymentId.equals(source.aggregateId())
                        && "payment".equals(source.producer())
                        && "PaymentOrder".equals(source.aggregateType()),
                INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
