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

import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.CHANNEL_CREDENTIAL_UNAVAILABLE;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.CHANNEL_RESPONSE_INVALID;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.contracts.payment.ChannelPaymentSubject;
import io.github.loadup.contracts.payment.ChannelPaymentWindow;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.channel.wechat.config.WechatCodepayProperties;
import io.github.loadup.payment.channel.wechat.protocol.WechatBindingGuard;
import io.github.loadup.payment.channel.wechat.protocol.WechatV2Client;
import io.github.loadup.payment.channel.wechat.protocol.WechatV2Method;
import io.github.loadup.payment.execution.error.ChannelSubmissionRejected;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelPaymentCodeInput;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRequest;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.ChannelPaymentValidation;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.WechatAccountIdentity;
import io.github.loadup.payment.execution.model.WechatCodepaySignal;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Original V2 micropay debit; recovery queries the original request without reusing the payer code.
 */
public final class WechatCodepayAdapter {
    private static final DateTimeFormatter EXPIRY = DateTimeFormatter.ofPattern("uuuuMMddHHmmss");
    private static final ZoneId PROTOCOL_ZONE = ZoneId.of("Asia/Shanghai");
    private final WechatV2Client client;
    private final WechatPaymentAdapter queries;
    private final WechatCodepayProperties properties;
    private final Clock clock;

    public WechatCodepayAdapter(
            WechatV2Client client, WechatPaymentAdapter queries, WechatCodepayProperties properties, Clock clock) {
        this.client = client;
        this.queries = queries;
        this.properties = properties;
        this.clock = clock;
    }

    public void validate(ChannelExecutionContext context, ChannelPaymentValidation request) {
        if (request == null) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        WechatBindingGuard.require(context, request.identity());
        if (request.method() != PaymentMethod.PAYMENT_CODE
                || !context.binding().capabilities().contains(PaymentMethod.PAYMENT_CODE)) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        if (!request.identity().channelRequestNo().matches("[A-Za-z0-9_-]{1,32}")
                || request.amount().getCent() > Integer.MAX_VALUE
                || !ChannelPaymentSubject.accepts(PaymentBrand.WECHAT, request.method(), request.subject())
                || !(request.input() instanceof ChannelPaymentCodeInput code)
                || !code.paymentCode().matches("1[0-5][0-9]{16}")
                || !ChannelPaymentWindow.canSubmit(PaymentBrand.WECHAT, clock.instant(), request.payableUntil())) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        if (!canReverse(context)) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        if (serverIp(context) == null) {
            throw new CommonException(CHANNEL_CREDENTIAL_UNAVAILABLE);
        }
    }

    public ChannelPaymentSubmission submit(ChannelExecutionContext context, ChannelPaymentRequest request) {
        if (request == null) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var original = request.payment();
        try {
            validate(
                    context,
                    new ChannelPaymentValidation(
                            original.identity(),
                            original.amount(),
                            original.method(),
                            request.subject(),
                            request.payableUntil(),
                            request.input()));
        } catch (CommonException local) {
            throw new ChannelSubmissionRejected(local);
        }
        var account = (WechatAccountIdentity) context.binding().identity();
        var fields = new TreeMap<String, String>();
        fields.put("appid", account.appId());
        fields.put("mch_id", account.merchantId());
        if (account.subMerchantId() != null) {
            fields.put("sub_mch_id", account.subMerchantId());
        }
        if (account.subAppId() != null) {
            fields.put("sub_appid", account.subAppId());
        }
        fields.put("out_trade_no", original.identity().channelRequestNo());
        fields.put("body", request.subject());
        fields.put("total_fee", Long.toString(original.amount().getCent()));
        fields.put("fee_type", "CNY");
        fields.put("spbill_create_ip", serverIp(context));
        fields.put(
                "time_expire",
                request.payableUntil()
                        .withNano(0)
                        .atZoneSameInstant(PROTOCOL_ZONE)
                        .format(EXPIRY));
        fields.put("auth_code", ((ChannelPaymentCodeInput) request.input()).paymentCode());
        fields.put("nonce_str", UUID.randomUUID().toString().replace("-", ""));
        fields.put("sign_type", "HMAC-SHA256");
        var verified = client.call(context.binding(), WechatV2Method.MICROPAY, fields);
        if (verified == null || verified.method() != WechatV2Method.MICROPAY) {
            throw new CommonException(CHANNEL_RESPONSE_INVALID);
        }
        var response = verified.fields();
        match(response, "return_code", "SUCCESS");
        match(response, "appid", account.appId());
        match(response, "mch_id", account.merchantId());
        if (!Objects.equals(account.subMerchantId(), response.get("sub_mch_id"))
                || !Objects.equals(account.subAppId(), response.get("sub_appid"))) {
            throw new CommonException(CHANNEL_RESPONSE_INVALID);
        }
        if (response.containsKey("out_trade_no")) {
            match(response, "out_trade_no", original.identity().channelRequestNo());
        }
        if (response.containsKey("total_fee")) {
            match(response, "total_fee", Long.toString(original.amount().getCent()));
        }
        if (response.containsKey("fee_type")) {
            match(response, "fee_type", "CNY");
        }
        if ("SUCCESS".equals(response.get("result_code"))) {
            match(response, "trade_type", "MICROPAY");
            match(response, "out_trade_no", original.identity().channelRequestNo());
            match(response, "total_fee", Long.toString(original.amount().getCent()));
            var tradeNo = response.get("transaction_id");
            if (tradeNo == null || !tradeNo.matches("[0-9]{1,64}")) {
                throw new CommonException(CHANNEL_RESPONSE_INVALID);
            }
            // Payment commits this signal before obtaining the canonical V3 success time.
            var paid = WechatCodepaySignal.paidSignal(
                    original.identity(),
                    original.amount(),
                    tradeNo,
                    PaymentObservation.Source.SUBMIT_RESPONSE,
                    verified.sourceDigest());
            return new ChannelPaymentSubmission(original.identity(), original.amount(), paid, null);
        }
        if (!"FAIL".equals(response.get("result_code"))) {
            throw new CommonException(CHANNEL_RESPONSE_INVALID);
        }
        String error = response.getOrDefault("err_code", "");
        // Only a signed, synchronous rejection of this single debit can prove no collection.
        // A duplicate order, paid order or transport error always requires an original-order lookup.
        var kind = ChannelPaymentOutcome.Kind.UNKNOWN;
        String digest = verified.sourceDigest();
        String category = "unknown";
        if ("USERPAYING".equals(error)) {
            kind = ChannelPaymentOutcome.Kind.ACCEPTED;
            category = "paying";
        } else if ("ORDERPAID".equals(error)) {
            var paid = WechatCodepaySignal.paidSignal(
                    original.identity(),
                    original.amount(),
                    response.get("transaction_id"),
                    PaymentObservation.Source.SUBMIT_RESPONSE,
                    digest);
            return new ChannelPaymentSubmission(original.identity(), original.amount(), paid, null);
        } else if (WechatCodepaySignal.confirmedRejection(error)) {
            if (response.containsKey("transaction_id")
                    || response.containsKey("time_end")
                    || response.containsKey("cash_fee")
                    || response.containsKey("bank_type")
                    || response.containsKey("coupon_fee")
                    || response.containsKey("settlement_total_fee")
                    || response.containsKey("trade_state")
                    || response.containsKey("trade_type") && !"MICROPAY".equals(response.get("trade_type"))) {
                throw new CommonException(CHANNEL_RESPONSE_INVALID);
            }
            category = error;
            if (!response.containsKey("out_trade_no")) {
                // V2 errors may omit the order. Require a second signed lookup on the original
                // account and order. Neither a missing trade nor a transport error suffices alone.
                var check = queries.query(
                        context,
                        ChannelPaymentTarget.forQuery(original.identity(), original.amount(), original.method()));
                if (!WechatCodepaySignal.WECHAT_CODEPAY_NOT_FOUND.matches(check)
                        || check.source() != PaymentObservation.Source.QUERY_RESPONSE
                        || !original.identity().equals(check.identity())
                        || !original.amount().equals(check.amount())) {
                    return new ChannelPaymentSubmission(original.identity(), original.amount(), check, null);
                }
                digest = DigestUtils.sha256("wechat-v2-rejection|" + digest + "|" + check.sourceDigest());
            }
            kind = ChannelPaymentOutcome.Kind.NO_COLLECTION;
        }
        var observed = new PaymentObservation(
                original.identity(),
                kind,
                original.amount(),
                null,
                null,
                PaymentObservation.Source.SUBMIT_RESPONSE,
                "wechat-v2-micropay:" + category + ":" + digest,
                digest);
        return new ChannelPaymentSubmission(original.identity(), original.amount(), observed, null);
    }

    boolean canReverse(ChannelExecutionContext context) {
        return properties.reverseBindings().contains(context.binding().id());
    }

    private String serverIp(ChannelExecutionContext context) {
        return properties.serverIps().get(context.binding().id());
    }

    private void match(Map<String, String> fields, String name, String value) {
        if (!value.equals(fields.get(name))) {
            throw new CommonException(CHANNEL_RESPONSE_INVALID);
        }
    }
}
