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
package io.github.loadup.payment.app.service;

import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.RefundOrder;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import io.github.loadup.payment.execution.model.RefundObservation;
import java.time.LocalDateTime;

final class RefundResultFixtures {
    static final LocalDateTime NOW = AttemptFixtures.NOW;

    static ChannelRefundExecution initial() {
        var refund = RefundOrder.init(
                "refund", "request", "payment", PaymentAmounts.cnyAmount(1000, "CNY"), "refund-request");
        var prepared = new PreparedChannelRefund(
                AttemptFixtures.prepared().attempt().identity(),
                refund.id(),
                refund.channelRefundNo(),
                refund.amount(),
                PaymentAmounts.cnyAmount(4000, "CNY"),
                "original-transaction");
        return new ChannelRefundExecution(
                "allocation",
                "order",
                "merchant",
                refund,
                prepared,
                NOW.minusMinutes(1),
                NOW.minusHours(1),
                null,
                null,
                null);
    }

    static ChannelRefundExecution update(
            ChannelRefundExecution previous,
            RefundOrder next,
            LocalDateTime submittedAt,
            String channelTransaction,
            LocalDateTime succeededAt) {
        return new ChannelRefundExecution(
                previous.allocationId(),
                previous.orderId(),
                previous.payeeMerchantId(),
                next,
                previous.prepared(),
                previous.createdAt(),
                previous.originalSucceededAt(),
                submittedAt,
                channelTransaction,
                succeededAt);
    }

    static RefundObservation observation(ChannelRefundOutcome.Kind kind, String key, RefundObservation.Source source) {
        var prepared = initial().prepared();
        return new RefundObservation(
                "refund",
                prepared.original(),
                prepared.channelRefundNo(),
                prepared.originalChannelTransactionNo(),
                kind,
                prepared.amount(),
                kind == ChannelRefundOutcome.Kind.SUCCEEDED ? "refund-transaction" : null,
                kind == ChannelRefundOutcome.Kind.SUCCEEDED ? NOW : null,
                source,
                key,
                "f".repeat(64),
                null);
    }
}
