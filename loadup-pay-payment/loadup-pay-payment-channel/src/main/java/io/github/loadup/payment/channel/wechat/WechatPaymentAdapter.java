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
package io.github.loadup.payment.channel.wechat;

import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.CHANNEL_RESPONSE_INVALID;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.INVALID_ARGUMENT;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.channel.wechat.protocol.WechatBindingGuard;
import io.github.loadup.payment.channel.wechat.protocol.WechatMethod;
import io.github.loadup.payment.channel.wechat.protocol.WechatProtocolClient;
import io.github.loadup.payment.channel.wechat.protocol.WechatResponseReader;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.PaymentCloseReview;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.WechatAccountIdentity;
import io.github.loadup.payment.execution.model.WechatCodepaySignal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import tools.jackson.databind.json.JsonMapper;

/** Query/close proofs always use the original order number and original merchant identity. */
public final class WechatPaymentAdapter {
    private final WechatProtocolClient client;
    private final WechatResponseReader responses;
    private final JsonMapper json;
    private final Clock clock;

    public WechatPaymentAdapter(WechatProtocolClient client, JsonMapper json, Clock clock) {
        this.client = client;
        this.responses = new WechatResponseReader(json);
        this.json = json;
        this.clock = clock;
    }

    public PaymentObservation query(ChannelExecutionContext context, ChannelPaymentTarget target) {
        return probe(context, target, false).observation();
    }

    private Probe probe(ChannelExecutionContext context, ChannelPaymentTarget target, boolean closing) {
        var account = original(context, target);
        boolean partner = account.subMerchantId() != null;
        var operation = partner ? WechatMethod.PARTNER_QUERY : WechatMethod.DIRECT_QUERY;
        var params = partner
                ? Map.of("sp_mchid", List.of(account.merchantId()), "sub_mchid", List.of(account.subMerchantId()))
                : Map.of("mchid", List.of(account.merchantId()));
        var response = client.call(
                context.binding(),
                operation,
                Map.of("out_trade_no", target.identity().channelRequestNo()),
                params,
                null);
        var data = responses.read(response, operation);
        if (response.status() != 200) {
            var unknown = observation(
                    target,
                    ChannelPaymentOutcome.Kind.UNKNOWN,
                    null,
                    null,
                    PaymentObservation.Source.QUERY_RESPONSE,
                    response.sourceDigest());
            if (response.status() == 404
                    && "ORDER_NOT_EXIST".equals(data.get("code"))
                    && data.get("transaction_id") == null
                    && data.get("success_time") == null
                    && data.get("trade_state") == null
                    && data.get("amount") == null
                    && (data.get("out_trade_no") == null
                            || target.identity().channelRequestNo().equals(data.get("out_trade_no")))) {
                if (target.method() == PaymentMethod.PAYMENT_CODE) {
                    return new Probe(WechatCodepaySignal.WECHAT_CODEPAY_NOT_FOUND.mark(unknown), null, false, true);
                }
                if (closing
                        && (target.method() == PaymentMethod.H5 || target.method() == PaymentMethod.JSAPI)
                        && target.payableUntil() != null
                        && !clock.instant().isBefore(target.payableUntil().toInstant())) {
                    unknown = PaymentCloseReview.WECHAT_EXPIRED_NOT_FOUND.observation(unknown);
                }
            }
            return new Probe(unknown, null, false, false);
        }
        responses.account(data, account);
        responses.match(data, "out_trade_no", target.identity().channelRequestNo());
        responses.amount(data, target.amount().getCent());
        var state = responses.text(data, "trade_state", 32);
        var tradeType = responses.optionalText(data, "trade_type", 16);
        var tradeNo = responses.optionalText(data, "transaction_id", 64);
        boolean codepay = target.method() == PaymentMethod.PAYMENT_CODE;
        if (codepay && tradeType != null && !"MICROPAY".equals(tradeType)) {
            throw new CommonException(CHANNEL_RESPONSE_INVALID);
        }
        boolean returned = codepay && "REVOKED".equals(state);
        if ("SUCCESS".equals(state)
                || "REFUND".equals(state)
                || returned && tradeNo != null && data.get("success_time") != null) {
            if (tradeNo == null) {
                throw new CommonException(CHANNEL_RESPONSE_INVALID);
            }
            final LocalDateTime succeededAt;
            try {
                succeededAt = OffsetDateTime.parse(responses.text(data, "success_time", 64))
                        .atZoneSameInstant(clock.getZone())
                        .toLocalDateTime();
            } catch (RuntimeException invalid) {
                throw new CommonException(CHANNEL_RESPONSE_INVALID);
            }
            return new Probe(
                    observation(
                            target,
                            returned
                                    ? ChannelPaymentOutcome.Kind.CLOSED_WITH_FUNDS_RETURNED
                                    : ChannelPaymentOutcome.Kind.SUCCEEDED,
                            tradeNo,
                            succeededAt,
                            PaymentObservation.Source.QUERY_RESPONSE,
                            response.sourceDigest()),
                    tradeType,
                    false,
                    false);
        }
        var kind = "NOTPAY".equals(state) || "USERPAYING".equals(state)
                ? ChannelPaymentOutcome.Kind.ACCEPTED
                : ChannelPaymentOutcome.Kind.UNKNOWN;
        boolean clean = tradeNo == null
                && data.get("success_time") == null
                && data.get("amount") instanceof Map<?, ?> amount
                && (amount.get("payer_total") == null || Integer.valueOf(0).equals(amount.get("payer_total")));
        boolean closed = "CLOSED".equals(state) && clean;
        var result = observation(
                target, kind, tradeNo, null, PaymentObservation.Source.QUERY_RESPONSE, response.sourceDigest());
        if (codepay && returned) {
            result = WechatCodepaySignal.WECHAT_REVERSE_FUNDS_REVIEW.mark(result);
        } else if (codepay && closed) {
            result = WechatCodepaySignal.WECHAT_REVERSE_CLOSED_UNPAID.mark(result);
        }
        return new Probe(
                result,
                tradeType,
                closed,
                codepay
                        && (kind == ChannelPaymentOutcome.Kind.ACCEPTED || "PAYERROR".equals(state))
                        && data.get("success_time") == null);
    }

    public ChannelPaymentSubmission recover(ChannelExecutionContext context, ChannelPaymentRecovery request) {
        if (request == null) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var observed =
                query(context, ChannelPaymentTarget.forQuery(request.identity(), request.amount(), request.method()));
        // Query does not return prepay_id; never create another prepay order during query recovery.
        return new ChannelPaymentSubmission(request.identity(), request.amount(), observed, null);
    }

    PaymentObservation reverse(
            ChannelExecutionContext context,
            ChannelPaymentTarget target,
            Consumer<PaymentObservation> checkpoint,
            boolean enabled) {
        var account = original(context, target);
        if (target.method() != PaymentMethod.PAYMENT_CODE
                || !context.binding().capabilities().contains(PaymentMethod.PAYMENT_CODE)) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var probe = probe(context, target, false);
        var before = probe.observation();
        if (before.kind() == ChannelPaymentOutcome.Kind.SUCCEEDED
                || before.kind() == ChannelPaymentOutcome.Kind.CLOSED_WITH_FUNDS_RETURNED
                || WechatCodepaySignal.WECHAT_REVERSE_FUNDS_REVIEW.matches(before)) {
            return before;
        }
        if (!enabled || !probe.reversible()) {
            return WechatCodepaySignal.WECHAT_REVERSE_UNRESOLVED.mark(before);
        }
        checkpoint.accept(WechatCodepaySignal.WECHAT_REVERSE_INTENT.mark(before));
        var partner = account.subMerchantId() != null;
        var operation = partner ? WechatMethod.PARTNER_REVERSE : WechatMethod.DIRECT_REVERSE;
        var body = new TreeMap<String, String>();
        body.put(partner ? "sp_appid" : "appid", account.appId());
        body.put(partner ? "sp_mchid" : "mchid", account.merchantId());
        if (partner) {
            body.put("sub_mchid", account.subMerchantId());
            if (account.subAppId() != null) {
                body.put("sub_appid", account.subAppId());
            }
        }
        var number = target.identity().channelRequestNo();
        var response = client.call(
                context.binding(), operation, Map.of("out_trade_no", number), Map.of(), json.writeValueAsString(body));
        var data = responses.read(response, operation);
        if (response.status() != 200 || data.containsKey("code")) {
            return WechatCodepaySignal.WECHAT_REVERSE_UNRESOLVED.mark(observation(
                    target,
                    ChannelPaymentOutcome.Kind.UNKNOWN,
                    null,
                    null,
                    PaymentObservation.Source.CLOSE_RESPONSE,
                    response.sourceDigest()));
        }
        responses.match(data, "out_trade_no", number);
        for (var field : body.entrySet()) {
            if (!field.getKey().endsWith("appid") || data.get(field.getKey()) != null) {
                responses.match(data, field.getKey(), field.getValue());
            }
        }
        if (account.subAppId() == null && data.get("sub_appid") != null) {
            throw new CommonException(CHANNEL_RESPONSE_INVALID);
        }
        return WechatCodepaySignal.WECHAT_REVERSE_ACK.mark(observation(
                target,
                ChannelPaymentOutcome.Kind.UNKNOWN,
                null,
                null,
                PaymentObservation.Source.CLOSE_RESPONSE,
                response.sourceDigest()));
    }

    public PaymentObservation close(ChannelExecutionContext context, ChannelPaymentTarget target) {
        var account = original(context, target);
        var original = probe(context, target, true);
        var before = original.observation();
        // A verified CLOSED query can authorize another close, never a release on its own.
        // The original attempt determines the product even when WeChat omits trade_type.
        if (before.kind() != ChannelPaymentOutcome.Kind.ACCEPTED && !original.canReconfirmClose()) {
            return before;
        }
        var method = target.method();
        if (method != PaymentMethod.JSAPI && method != PaymentMethod.H5) {
            return before;
        }
        var expectedType = method == PaymentMethod.JSAPI ? "JSAPI" : "MWEB";
        if (!context.binding().capabilities().contains(method)
                || original.tradeType() != null && !expectedType.equals(original.tradeType())) {
            return before;
        }
        boolean partner = account.subMerchantId() != null;
        var operation = partner ? WechatMethod.PARTNER_CLOSE : WechatMethod.DIRECT_CLOSE;
        Map<String, String> body = partner
                ? Map.of("sp_mchid", account.merchantId(), "sub_mchid", account.subMerchantId())
                : Map.of("mchid", account.merchantId());
        var response = client.call(
                context.binding(),
                operation,
                Map.of("out_trade_no", target.identity().channelRequestNo()),
                Map.of(),
                json.writeValueAsString(body));
        if (response.method() != operation) {
            throw new CommonException(CHANNEL_RESPONSE_INVALID);
        }
        if (response.status() != 204) {
            return probe(context, target, true).observation();
        }
        if (!"".equals(response.payload())
                || response.sourceDigest() == null
                || !response.sourceDigest().matches("[0-9a-f]{64}")) {
            throw new CommonException(CHANNEL_RESPONSE_INVALID);
        }
        var digest = DigestUtils.sha256(
                (original.canReconfirmClose() ? "wechat-reconfirmed-close-v1|" : "wechat-unpaid-close-v1|")
                        + before.sourceDigest() + "|" + response.sourceDigest());
        return observation(
                target,
                ChannelPaymentOutcome.Kind.NO_COLLECTION,
                before.channelTransactionNo(),
                null,
                PaymentObservation.Source.CLOSE_RESPONSE,
                digest);
    }

    private WechatAccountIdentity original(ChannelExecutionContext context, ChannelPaymentTarget target) {
        if (target == null) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var account = WechatBindingGuard.require(context, target.identity());
        if (!target.identity().channelRequestNo().matches("[A-Za-z0-9_-]{1,32}")) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return account;
    }

    private PaymentObservation observation(
            ChannelPaymentTarget target,
            ChannelPaymentOutcome.Kind kind,
            String tradeNo,
            LocalDateTime succeededAt,
            PaymentObservation.Source source,
            String digest) {
        return new PaymentObservation(
                target.identity(),
                kind,
                target.amount(),
                tradeNo,
                succeededAt,
                source,
                source.name().toLowerCase(Locale.ROOT) + ":" + digest,
                digest);
    }

    private record Probe(
            PaymentObservation observation, String tradeType, boolean canReconfirmClose, boolean reversible) {
        @Override
        public String toString() {
            return ToStringAsJson.reflectionToString(this);
        }
    }
}
