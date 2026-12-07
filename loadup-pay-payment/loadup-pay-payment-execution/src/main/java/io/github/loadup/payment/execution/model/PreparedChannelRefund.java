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

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentAmounts;
import java.util.Objects;

/**
 * Refund prepared for submission to a channel.
 *
 * @param original original channel payment identity
 * @param refundId refund id
 * @param channelRefundNo channel refund number
 * @param amount refund amount
 * @param originalAmount original payment amount
 * @param originalChannelTransactionNo original channel transaction number
 */
public record PreparedChannelRefund(
        ChannelPaymentIdentity original,
        String refundId,
        String channelRefundNo,
        Money amount,
        Money originalAmount,
        String originalChannelTransactionNo) {
    public PreparedChannelRefund {
        Objects.requireNonNull(original);
        DomainChecks.id(refundId);
        DomainChecks.text(channelRefundNo, 64);
        PaymentAmounts.cnyAmount(amount);
        PaymentAmounts.cnyAmount(originalAmount);
        DomainChecks.text(originalChannelTransactionNo, 128);
        require(
                amount.getCent() > 0
                        && amount.getCent() <= originalAmount.getCent()
                        && amount.getCurrencyValue().equals(originalAmount.getCurrencyValue()),
                INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
