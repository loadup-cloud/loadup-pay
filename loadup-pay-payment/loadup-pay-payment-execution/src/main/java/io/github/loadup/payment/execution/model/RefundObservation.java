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
import io.github.loadup.contracts.payment.PaymentBrand;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * Verified, account-bound adapter facts only. No HTTP binding or merchant-supplied success
 * evidence. channelRefundTransactionNo is the provider refund reference: a vendor-issued ID or a
 * stable canonical representation of the verified natural refund key when the provider has no
 * independent refund ID. acceptedAt is optional verified provider acceptance metadata, never
 * terminal refund or capacity-release proof.
 */
public record RefundObservation(
        String refundId,
        ChannelPaymentIdentity original,
        String channelRefundNo,
        String originalChannelTransactionNo,
        ChannelRefundOutcome.Kind kind,
        Money amount,
        String channelRefundTransactionNo,
        LocalDateTime succeededAt,
        Source source,
        String receiptKey,
        String sourceDigest,
        LocalDateTime acceptedAt) {
    public static final String WECHAT_SUBMIT_SUCCESS = "wechat-refund-submit-success:";

    public boolean wechatSubmitSuccess() {
        return original.channel() == PaymentBrand.WECHAT
                && source == Source.SUBMIT_RESPONSE
                && kind == ChannelRefundOutcome.Kind.ACCEPTED
                && receiptKey.equals(WECHAT_SUBMIT_SUCCESS + sourceDigest);
    }

    public RefundObservation {
        DomainChecks.id(refundId);
        Objects.requireNonNull(original);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(source);
        DomainChecks.text(channelRefundNo, 64);
        DomainChecks.text(originalChannelTransactionNo, 128);
        PaymentAmounts.cnyAmount(amount);
        require(amount.getCent() > 0, INVALID_ARGUMENT);
        DomainChecks.text(receiptKey, 128);
        require(sourceDigest != null && sourceDigest.matches("[0-9a-f]{64}"), INVALID_ARGUMENT);
        if (kind == ChannelRefundOutcome.Kind.SUCCEEDED) {
            DomainChecks.text(channelRefundTransactionNo, 128);
            Objects.requireNonNull(succeededAt);
            succeededAt = succeededAt.truncatedTo(ChronoUnit.MICROS);
        } else {
            require(succeededAt == null, INVALID_ARGUMENT);
            if (channelRefundTransactionNo != null) {
                // A verified WeChat refund_id identifies an execution even before final settlement.
                require(
                        original.channel() == PaymentBrand.WECHAT
                                && (kind != ChannelRefundOutcome.Kind.FAILED_WITH_NO_REFUND
                                        || source != Source.SUBMIT_RESPONSE),
                        INVALID_ARGUMENT);
                DomainChecks.text(channelRefundTransactionNo, 64);
            }
        }
        if (acceptedAt != null) {
            acceptedAt = acceptedAt.truncatedTo(ChronoUnit.MICROS);
            require(succeededAt == null || !acceptedAt.isAfter(succeededAt), INVALID_ARGUMENT);
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }

    public enum Source {
        SUBMIT_RESPONSE,
        QUERY_RESPONSE,
        CALLBACK
    }
}
