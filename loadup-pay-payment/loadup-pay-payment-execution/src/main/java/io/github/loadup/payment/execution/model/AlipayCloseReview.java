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
package io.github.loadup.payment.execution.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.contracts.payment.PaymentBrand;
import java.util.Arrays;
import java.util.Optional;

/** Stable per-attempt query receipts for ambiguous close results. Never a no-collection proof. */
public enum AlipayCloseReview {
    ALIPAY_EXPIRED_H5_NOT_FOUND,
    ALIPAY_CLOSED_UNCONFIRMED,
    ALIPAY_CLOSED_WITH_PAYMENT_DATE;

    public PaymentObservation observation(PaymentObservation query) {
        require(
                query.identity().channel() == PaymentBrand.ALIPAY
                        && query.source() == PaymentObservation.Source.QUERY_RESPONSE
                        && query.kind() == ChannelPaymentOutcome.Kind.UNKNOWN,
                INVALID_ARGUMENT);
        return new PaymentObservation(
                query.identity(),
                query.kind(),
                query.amount(),
                query.channelTransactionNo(),
                null,
                query.source(),
                name(),
                query.sourceDigest());
    }

    public static Optional<AlipayCloseReview> from(PaymentObservation observation) {
        if (observation.identity().channel() != PaymentBrand.ALIPAY
                || observation.source() != PaymentObservation.Source.QUERY_RESPONSE
                || observation.kind() != ChannelPaymentOutcome.Kind.UNKNOWN) {
            return Optional.empty();
        }
        return Arrays.stream(values())
                .filter(reason -> reason.name().equals(observation.receiptKey()))
                .findFirst();
    }
}
