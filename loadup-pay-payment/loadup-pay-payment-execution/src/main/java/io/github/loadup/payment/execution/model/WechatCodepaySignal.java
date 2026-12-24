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

import io.github.loadup.commons.money.Money;
import java.util.Set;

/** Reserved per-attempt receipt keys. An acknowledged reversal alone cannot prove no collection. */
public enum WechatCodepaySignal {
    WECHAT_CODEPAY_SUCCESS_NOTICE,
    WECHAT_CODEPAY_ALREADY_PAID,
    WECHAT_CODEPAY_NOT_FOUND,
    WECHAT_REVERSE_INTENT,
    WECHAT_REVERSE_ACK,
    WECHAT_REVERSE_CLOSED_UNPAID,
    WECHAT_REVERSE_UNRESOLVED,
    WECHAT_REVERSE_FUNDS_REVIEW,
    WECHAT_REVERSE_BLOCKED;

    private static final Set<String> REJECTED =
            Set.of("AUTHCODEEXPIRE", "AUTH_CODE_ERROR", "AUTH_CODE_INVALID", "NOTENOUGH", "NOTSUPORTCARD");

    public static boolean confirmedRejection(String error) {
        return REJECTED.contains(error);
    }

    public static boolean rejectedSubmission(PaymentObservation value) {
        return value.source() == PaymentObservation.Source.SUBMIT_RESPONSE
                && value.kind() == ChannelPaymentOutcome.Kind.NO_COLLECTION
                && value.channelTransactionNo() == null
                && REJECTED.stream()
                        .anyMatch(code ->
                                value.receiptKey().equals("wechat-v2-micropay:" + code + ":" + value.sourceDigest()));
    }

    public static PaymentObservation paidSignal(
            ChannelPaymentIdentity identity,
            Money amount,
            String transaction,
            PaymentObservation.Source source,
            String digest) {
        var signal = transaction == null ? WECHAT_CODEPAY_ALREADY_PAID : WECHAT_CODEPAY_SUCCESS_NOTICE;
        return new PaymentObservation(
                identity, ChannelPaymentOutcome.Kind.UNKNOWN, amount, transaction, null, source, signal.name(), digest);
    }

    public static boolean paidSignal(PaymentObservation value) {
        return value != null
                && (WECHAT_CODEPAY_SUCCESS_NOTICE.matches(value) || WECHAT_CODEPAY_ALREADY_PAID.matches(value));
    }

    public PaymentObservation mark(PaymentObservation value) {
        return new PaymentObservation(
                value.identity(),
                ChannelPaymentOutcome.Kind.UNKNOWN,
                value.amount(),
                value.channelTransactionNo(),
                null,
                value.source(),
                name(),
                value.sourceDigest());
    }

    public boolean matches(PaymentObservation value) {
        return value.kind() == ChannelPaymentOutcome.Kind.UNKNOWN && name().equals(value.receiptKey());
    }
}
