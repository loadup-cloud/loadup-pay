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
package io.github.loadup.payment.domain.model;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Claim that one channel refund transaction belongs to a refund.
 *
 * @param id claim id
 * @param refundId refund id
 * @param original original channel payment identity
 * @param channelRefundNo channel refund number
 * @param originalChannelTransactionNo original channel transaction number
 * @param amount refund amount
 * @param channelRefundTransactionNo channel refund transaction number
 * @param succeededAt refund success time in the business zone
 * @param receiptId receipt that recorded the claim
 */
public record RefundTransactionClaim(
        String id,
        String refundId,
        ChannelPaymentIdentity original,
        String channelRefundNo,
        String originalChannelTransactionNo,
        Money amount,
        String channelRefundTransactionNo,
        LocalDateTime succeededAt,
        String receiptId) {
    public RefundTransactionClaim {
        DomainChecks.id(id);
        DomainChecks.id(refundId);
        Objects.requireNonNull(original);
        DomainChecks.text(channelRefundNo, 64);
        DomainChecks.text(originalChannelTransactionNo, 128);
        PaymentAmounts.cnyAmount(amount);
        DomainChecks.positive(amount.getCent());
        DomainChecks.text(channelRefundTransactionNo, 128);
        Objects.requireNonNull(succeededAt);
        DomainChecks.id(receiptId);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
