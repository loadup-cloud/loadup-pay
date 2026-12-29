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
package io.github.loadup.payment.channel.alipay;

import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.CHANNEL_RESPONSE_INVALID;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.INVALID_ARGUMENT;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.channel.alipay.protocol.AlipayBindingGuard;
import io.github.loadup.payment.channel.alipay.protocol.AlipayMethod;
import io.github.loadup.payment.channel.alipay.protocol.AlipayProtocolClient;
import io.github.loadup.payment.channel.alipay.protocol.AlipayProtocolTime;
import io.github.loadup.payment.channel.alipay.protocol.AlipayResponseReader;
import io.github.loadup.payment.channel.alipay.protocol.AlipayVerifiedResponse;
import io.github.loadup.payment.execution.model.AlipayJsapiChannelAction;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.PaymentCloseReview;
import io.github.loadup.payment.execution.model.PaymentObservation;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verified collection queries and unpaid-only close; never treats a closed/refunded trade as
 * uncollected.
 */
public final class AlipayPaymentAdapter {
    private final AlipayProtocolClient client;
    private final JsonMapper json;
    private final AlipayResponseReader responses;
    private final Clock clock;

    private final boolean sandboxH5;

    public AlipayPaymentAdapter(AlipayProtocolClient client, JsonMapper json, Clock clock, boolean sandboxH5) {
        this.sandboxH5 = sandboxH5;
        this.client = client;
        this.json = json;
        this.responses = new AlipayResponseReader(json);
        this.clock = clock;
    }

    public PaymentObservation query(ChannelExecutionContext context, ChannelPaymentTarget target) {
        requireTarget(context, target);
        return interpret(context, target, lookup(context, target));
    }

    private AlipayVerifiedResponse lookup(ChannelExecutionContext context, ChannelPaymentTarget target) {
        return client.call(
                context.binding(),
                AlipayMethod.QUERY,
                json.writeValueAsString(Map.of("out_trade_no", target.identity().channelRequestNo())),
                Map.of());
    }

    private PaymentObservation interpret(
            ChannelExecutionContext context, ChannelPaymentTarget target, AlipayVerifiedResponse verified) {
        var response = responses.read(verified, AlipayMethod.QUERY);
        responses.matchIfPresent(response, "out_trade_no", target.identity().channelRequestNo());
        String transactionNo = null;
        LocalDateTime succeededAt = null;
        var kind = ChannelPaymentOutcome.Kind.UNKNOWN;
        if ("10000".equals(responses.text(response, "code"))) {
            responses.requireMatch(response, "out_trade_no", target.identity().channelRequestNo());
            responses.requireAmount(
                    responses.text(response, "total_amount"), target.amount().getCent());
            responses.matchIfPresent(response, "trans_currency", "CNY");
            transactionNo = responses.requiredText(response, "trade_no", 64);
            String status = responses.requiredText(response, "trade_status", 64);
            if ("TRADE_SUCCESS".equals(status) || "TRADE_FINISHED".equals(status)) {
                // Domestic direct WAP uses CNY and may omit the currency on query.
                var binding = context.binding();
                if (binding.accessMode() != AccessMode.DIRECT
                        || target.method() != PaymentMethod.H5
                        || !binding.capabilities().contains(PaymentMethod.H5)) {
                    responses.requireMatch(response, "trans_currency", "CNY");
                }
                try {
                    succeededAt = AlipayProtocolTime.businessTime(
                            responses.requiredText(response, "send_pay_date", 32), clock.getZone());
                } catch (RuntimeException invalidTime) {
                    throw new CommonException(CHANNEL_RESPONSE_INVALID);
                }
                kind = ChannelPaymentOutcome.Kind.SUCCEEDED;
            } else if ("WAIT_BUYER_PAY".equals(status)) {
                if (response.get("send_pay_date") != null) {
                    throw new CommonException(CHANNEL_RESPONSE_INVALID);
                }
                kind = ChannelPaymentOutcome.Kind.ACCEPTED;
            }
            // TRADE_CLOSED also means fully refunded after collection. It cannot prove NO_COLLECTION.
        }
        return new PaymentObservation(
                target.identity(),
                kind,
                target.amount(),
                transactionNo,
                succeededAt,
                PaymentObservation.Source.QUERY_RESPONSE,
                verified.method().operation() + ":" + verified.sourceDigest(),
                verified.sourceDigest());
    }

    public ChannelPaymentSubmission recover(ChannelExecutionContext context, ChannelPaymentRecovery request) {
        if (request == null) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var observed =
                query(context, ChannelPaymentTarget.forQuery(request.identity(), request.amount(), request.method()));
        // Both the initial CREATE and recovery use the original second-truncated deadline, never a new
        // window.
        var expiry = request.payableUntil().withNano(0);
        var action = request.method() == PaymentMethod.JSAPI
                        && observed.kind() == ChannelPaymentOutcome.Kind.ACCEPTED
                        && clock.instant().isBefore(expiry.toInstant())
                ? new AlipayJsapiChannelAction(observed.channelTransactionNo(), expiry)
                : null;
        return new ChannelPaymentSubmission(request.identity(), request.amount(), observed, action);
    }

    public PaymentObservation close(
            ChannelExecutionContext context, ChannelPaymentTarget target, Consumer<PaymentObservation> beforeClose) {
        // Establish an unpaid original transaction before invoking the provider's unpaid-only close.
        requireTarget(context, target);
        var first = lookup(context, target);
        var before = interpret(context, target, first);
        if (sandboxH5
                && target.method() == PaymentMethod.H5
                && target.payableUntil() != null
                && !clock.instant().isBefore(target.payableUntil().toInstant().plusSeconds(60))
                && context.binding().accessMode() == AccessMode.DIRECT
                && context.binding().capabilities().equals(Set.of(PaymentMethod.H5))
                && absent(first, target, AlipayMethod.QUERY)) {
            return closeExpiredSandboxH5(context, target, first);
        }
        if (before.kind() != ChannelPaymentOutcome.Kind.ACCEPTED) {
            return classifyCloseQuery(context, target, first, before);
        }
        // A failed checkpoint must prevent the irreversible request, including on a retry.
        beforeClose.accept(before);
        var verified = client.call(
                context.binding(),
                AlipayMethod.CLOSE,
                json.writeValueAsString(Map.of(
                        "out_trade_no",
                        target.identity().channelRequestNo(),
                        "trade_no",
                        before.channelTransactionNo())),
                Map.of());
        var response = responses.read(verified, AlipayMethod.CLOSE);
        responses.matchIfPresent(response, "out_trade_no", target.identity().channelRequestNo());
        responses.matchIfPresent(response, "trade_no", before.channelTransactionNo());
        if (!"10000".equals(responses.text(response, "code"))) {
            // Payment can win between query and close. Only the original query can resolve that race.
            var last = lookup(context, target);
            return classifyCloseQuery(context, target, last, interpret(context, target, last));
        }
        responses.requireMatch(response, "out_trade_no", target.identity().channelRequestNo());
        responses.requireMatch(response, "trade_no", before.channelTransactionNo());
        // Both signed responses are needed for the no-collection conclusion; preserve a composite
        // source digest.
        var digest = DigestUtils.sha256("alipay-close|" + before.sourceDigest() + "|" + verified.sourceDigest());
        return new PaymentObservation(
                target.identity(),
                ChannelPaymentOutcome.Kind.NO_COLLECTION,
                target.amount(),
                before.channelTransactionNo(),
                null,
                PaymentObservation.Source.CLOSE_RESPONSE,
                "trade-close:" + digest,
                digest);
    }

    private PaymentObservation classifyCloseQuery(
            ChannelExecutionContext context,
            ChannelPaymentTarget target,
            AlipayVerifiedResponse verified,
            PaymentObservation observed) {
        if (observed.kind() != ChannelPaymentOutcome.Kind.UNKNOWN) {
            return observed;
        }
        var body = responses.read(verified, AlipayMethod.QUERY);
        if ("10000".equals(responses.text(body, "code")) && "TRADE_CLOSED".equals(body.get("trade_status"))) {
            // WAIT_BUYER_PAY is only a snapshot. Collection and refund may have won the race.
            var review = body.get("send_pay_date") == null
                    ? PaymentCloseReview.ALIPAY_CLOSED_UNCONFIRMED
                    : PaymentCloseReview.ALIPAY_CLOSED_WITH_PAYMENT_DATE;
            return review.observation(observed);
        }
        // Use the original deadline for escalation only. A missing trade never authorizes release.
        if (target.method() != null
                && !(sandboxH5 && target.method() == PaymentMethod.H5)
                && target.payableUntil() != null
                && !clock.instant().isBefore(target.payableUntil().toInstant())
                && context.binding().capabilities().contains(target.method())
                && "40004".equals(responses.text(body, "code"))
                && "ACQ.TRADE_NOT_EXIST".equals(responses.text(body, "sub_code"))) {
            var reason = target.method() == PaymentMethod.H5
                    ? PaymentCloseReview.ALIPAY_EXPIRED_H5_NOT_FOUND
                    : PaymentCloseReview.ALIPAY_EXPIRED_NOT_FOUND;
            return reason.observation(observed);
        }
        return observed;
    }

    // Sandbox WAP may never create a trade. A missing query alone cannot release a reservation.
    private PaymentObservation closeExpiredSandboxH5(
            ChannelExecutionContext context, ChannelPaymentTarget target, AlipayVerifiedResponse first) {
        var close = client.exchangeVerified(
                context.binding(),
                AlipayMethod.CLOSE,
                json.writeValueAsString(Map.of("out_trade_no", target.identity().channelRequestNo())),
                Map.of());
        var last = lookup(context, target);
        var observed = interpret(context, target, last);
        if (!absent(close.response(), target, AlipayMethod.CLOSE) || !absent(last, target, AlipayMethod.QUERY)) {
            return observed;
        }
        var digest = DigestUtils.sha256("sandbox-h5-expired-v1|" + target.payableUntil() + "|"
                + target.identity().channelRequestNo() + "|" + first.sourceDigest() + "|"
                + close.requestSha256() + "|" + close.response().sourceDigest() + "|" + last.sourceDigest());
        return new PaymentObservation(
                target.identity(),
                ChannelPaymentOutcome.Kind.NO_COLLECTION,
                target.amount(),
                null,
                null,
                PaymentObservation.Source.CLOSE_RESPONSE,
                "sandbox-h5-expired:" + digest,
                digest);
    }

    private boolean absent(AlipayVerifiedResponse verified, ChannelPaymentTarget target, AlipayMethod method) {
        var body = responses.read(verified, method);
        // Sandbox close errors omit out_trade_no. Both bracketing queries must echo it.
        boolean matches = method == AlipayMethod.CLOSE && !body.containsKey("out_trade_no")
                || target.identity().channelRequestNo().equals(responses.text(body, "out_trade_no"));
        return "40004".equals(responses.text(body, "code"))
                && "ACQ.TRADE_NOT_EXIST".equals(responses.text(body, "sub_code"))
                && matches
                && body.get("trade_no") == null
                && body.get("trade_status") == null
                && body.get("send_pay_date") == null;
    }

    private void requireTarget(ChannelExecutionContext context, ChannelPaymentTarget target) {
        if (target == null) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        AlipayBindingGuard.require(context, target.identity());
    }
}
