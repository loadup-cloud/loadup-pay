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
package io.github.loadup.payment.channel.unionpay;

import static io.github.loadup.payment.channel.unionpay.AcpClient.match;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.CHANNEL_RESPONSE_INVALID;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.channel.api.spi.ChannelNotificationProvider;
import io.github.loadup.payment.channel.api.spi.ChannelProvider;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelNotificationAcknowledgement;
import io.github.loadup.payment.execution.model.ChannelNotificationHint;
import io.github.loadup.payment.execution.model.ChannelNotificationInput;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentRequest;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.ChannelPaymentValidation;
import io.github.loadup.payment.execution.model.ChannelRefundNotificationHint;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.NoChannelInput;
import io.github.loadup.payment.execution.model.PaymentCloseReview;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import io.github.loadup.payment.execution.model.RefundObservation;
import io.github.loadup.payment.execution.model.UnionpayH5ChannelAction;
import io.github.loadup.payment.execution.model.UnionpayQrChannelAction;
import io.github.loadup.payment.execution.model.VerifiedChannelNotification;
import io.github.loadup.payment.execution.model.VerifiedChannelRefundNotification;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/** Direct ACP payments. Only a verified original transaction query can settle funds. */
public final class UnionpayProvider implements ChannelProvider, ChannelNotificationProvider {
    private static final ZoneId CHINA = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("uuuuMMddHHmmss").withResolverStyle(ResolverStyle.STRICT);
    private final AcpClient client;
    private final Clock clock;

    UnionpayProvider(AcpClient client, Clock clock) {
        this.client = client;
        this.clock = clock;
    }

    @Override
    public PaymentBrand channel() {
        return PaymentBrand.UNIONPAY;
    }

    @Override
    public void validate(ChannelExecutionContext context, ChannelPaymentValidation request) {
        var account = client.account(context);
        if (request.method() != PaymentMethod.QR_CODE && request.method() != PaymentMethod.H5
                || request.method() == PaymentMethod.H5 && account.frontUrl() == null
                || request.amount().getCent() > 999999999999L
                || !(request.input() instanceof NoChannelInput)) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
    }

    private static String product(String original) {
        if (!original.matches("[0-9]{14}[HQ][a-f0-9]{17}")) throw new CommonException(INVALID_ARGUMENT);
        return original.charAt(14) == 'H' ? "000201" : "000000";
    }

    private static Map<String, String> request(String order, String type, String subtype, String biz) {
        if (order == null || !order.matches("[0-9]{14}[HQR][a-f0-9]{17}")) throw new CommonException(INVALID_ARGUMENT);
        return new TreeMap<>(Map.of(
                "orderId",
                order,
                "txnTime",
                order.substring(0, 14),
                "txnType",
                type,
                "txnSubType",
                subtype,
                "bizType",
                biz,
                "channelType",
                "08"));
    }

    @Override
    public ChannelPaymentSubmission submit(ChannelExecutionContext context, ChannelPaymentRequest request) {
        var payment = request.payment();
        var id = payment.identity();
        validate(
                context,
                new ChannelPaymentValidation(
                        id,
                        payment.amount(),
                        payment.method(),
                        request.subject(),
                        request.payableUntil(),
                        request.input()));
        var account = client.account(context);
        boolean qr = payment.method() == PaymentMethod.QR_CODE;
        var fields = request(id.channelRequestNo(), "01", qr ? "07" : "01", qr ? "000000" : "000201");
        var expiry = request.payableUntil().truncatedTo(ChronoUnit.SECONDS);
        if (!expiry.toInstant().isAfter(clock.instant())) throw new CommonException(INVALID_ARGUMENT);
        fields.put("payTimeout", TIME.format(expiry.atZoneSameInstant(CHINA)));
        fields.put("txnAmt", Long.toString(payment.amount().getCent()));
        fields.put("currencyCode", "156");
        fields.put("backUrl", account.backUrl().toASCIIString());
        if (!qr) {
            fields.put("frontUrl", account.frontUrl().toASCIIString());
            var action = new UnionpayH5ChannelAction(client.gateway(), client.sign(account, fields), expiry);
            return new ChannelPaymentSubmission(id, payment.amount(), null, action);
        }
        var data = client.exchange(account, fields);
        String digest = proof(data);
        boolean accepted = "00".equals(data.get("respCode"));
        var observation = new PaymentObservation(
                id,
                accepted ? ChannelPaymentOutcome.Kind.ACCEPTED : ChannelPaymentOutcome.Kind.UNKNOWN,
                payment.amount(),
                null,
                null,
                PaymentObservation.Source.SUBMIT_RESPONSE,
                "acp-qr:" + digest,
                digest);
        return new ChannelPaymentSubmission(
                id,
                payment.amount(),
                observation,
                accepted ? new UnionpayQrChannelAction(data.get("qrCode"), expiry) : null);
    }

    private static String proof(Map<String, String> data) {
        return DigestUtils.sha256(AcpClient.canonical(data));
    }

    private static boolean success(Map<String, String> data) {
        return "00".equals(data.get("respCode")) && "00".equals(data.get("origRespCode"));
    }

    private static String transaction(Map<String, String> data, long cents, String type, String subtype) {
        match(data, "txnType", type);
        match(data, "txnSubType", subtype);
        match(data, "currencyCode", "156");
        String amount = data.getOrDefault("txnAmt", "");
        String number = data.getOrDefault("queryId", "");
        if (!amount.matches("[0-9]{1,12}")
                || Long.parseLong(amount) != cents
                || !number.matches("[A-Za-z0-9]{20,21}")) {
            throw new CommonException(CHANNEL_RESPONSE_INVALID);
        }
        return number;
    }

    private LocalDateTime settled(Map<String, String> data) {
        var sent = LocalDateTime.parse(data.get("txnTime"), TIME);
        String trace = data.get("traceTime");
        if (trace == null || !trace.matches("[0-9]{10}")) throw new CommonException(CHANNEL_RESPONSE_INVALID);
        int year = sent.getYear();
        if (sent.getMonthValue() == 12 && trace.startsWith("01")) year++;
        var at = LocalDateTime.parse(year + trace, TIME).atZone(CHINA);
        if (at.toInstant().isAfter(clock.instant().plusSeconds(300)))
            throw new CommonException(CHANNEL_RESPONSE_INVALID);
        return at.withZoneSameInstant(clock.getZone()).toLocalDateTime();
    }

    private static String subtype(PaymentMethod method) {
        if (method == PaymentMethod.QR_CODE) return "07";
        if (method == PaymentMethod.H5) return "01";
        throw new CommonException(UNSUPPORTED_CAPABILITY);
    }

    @Override
    public PaymentObservation query(ChannelExecutionContext context, ChannelPaymentTarget target) {
        return lookup(context, target, false);
    }

    private PaymentObservation lookup(ChannelExecutionContext context, ChannelPaymentTarget target, boolean closing) {
        var fields = request(
                target.identity().channelRequestNo(),
                "00",
                "00",
                product(target.identity().channelRequestNo()));
        var data = client.exchange(client.account(context), fields);
        String digest = proof(data);
        boolean paid = success(data);
        if (paid && data.containsKey("bizType")) match(data, "bizType", fields.get("bizType"));
        String number = paid ? transaction(data, target.amount().getCent(), "01", subtype(target.method())) : null;
        var observation = new PaymentObservation(
                target.identity(),
                paid ? ChannelPaymentOutcome.Kind.SUCCEEDED : ChannelPaymentOutcome.Kind.UNKNOWN,
                target.amount(),
                number,
                paid ? settled(data) : null,
                PaymentObservation.Source.QUERY_RESPONSE,
                "acp-query:" + digest,
                digest);
        if (closing
                && target.payableUntil() != null
                && !clock.instant().isBefore(target.payableUntil().toInstant())
                && "34".equals(data.get("respCode"))
                && !data.containsKey("queryId")
                && !data.containsKey("origRespCode")) {
            return PaymentCloseReview.UNIONPAY_EXPIRED_NOT_FOUND.observation(observation);
        }
        return observation;
    }

    @Override
    public ChannelPaymentSubmission recover(ChannelExecutionContext context, ChannelPaymentRecovery request) {
        var target = ChannelPaymentTarget.forQuery(request.identity(), request.amount(), request.method());
        return new ChannelPaymentSubmission(request.identity(), request.amount(), query(context, target), null);
    }

    @Override
    public PaymentObservation close(
            ChannelExecutionContext context, ChannelPaymentTarget target, Consumer<PaymentObservation> beforeClose) {
        // ACP consumption cancellation reverses paid funds. Expiry alone cannot establish non-collection.
        return lookup(context, target, true);
    }

    @Override
    public boolean canRefund(PreparedChannelRefund refund) {
        return refund != null
                && refund.original().channel() == channel()
                && refund.originalChannelTransactionNo().matches("[A-Za-z0-9]{20,21}");
    }

    @Override
    public RefundObservation submitRefund(ChannelExecutionContext context, PreparedChannelRefund refund) {
        var account = client.account(context);
        var fields = request(
                refund.channelRefundNo(), "04", "00", product(refund.original().channelRequestNo()));
        fields.put("origQryId", refund.originalChannelTransactionNo());
        fields.put("reqReserved", refund.original().channelRequestNo());
        fields.put("txnAmt", Long.toString(refund.amount().getCent()));
        fields.put("backUrl", account.backUrl().toASCIIString() + "/refund");
        return refundResult(refund, client.exchange(account, fields), false);
    }

    private RefundObservation refundResult(PreparedChannelRefund refund, Map<String, String> data, boolean query) {
        String digest = proof(data);
        boolean paid = query && success(data);
        String number = null;
        if (paid) {
            match(data, "reqReserved", refund.original().channelRequestNo());
            if (data.containsKey("origQryId")) match(data, "origQryId", refund.originalChannelTransactionNo());
            if (data.containsKey("origOrderId"))
                match(data, "origOrderId", refund.original().channelRequestNo());
            number = transaction(data, refund.amount().getCent(), "04", "00");
        }
        var kind = paid
                ? ChannelRefundOutcome.Kind.SUCCEEDED
                : !query && "00".equals(data.get("respCode"))
                        ? ChannelRefundOutcome.Kind.ACCEPTED
                        : ChannelRefundOutcome.Kind.UNKNOWN;
        return new RefundObservation(
                refund.refundId(),
                refund.original(),
                refund.channelRefundNo(),
                refund.originalChannelTransactionNo(),
                kind,
                refund.amount(),
                number,
                paid ? settled(data) : null,
                query ? RefundObservation.Source.QUERY_RESPONSE : RefundObservation.Source.SUBMIT_RESPONSE,
                "acp-refund:" + digest,
                digest,
                null);
    }

    @Override
    public RefundObservation queryRefund(ChannelExecutionContext context, PreparedChannelRefund refund) {
        return refundResult(
                refund,
                client.exchange(
                        client.account(context),
                        request(
                                refund.channelRefundNo(),
                                "00",
                                "00",
                                product(refund.original().channelRequestNo()))),
                true);
    }

    @Override
    public RefundObservation recoverRefund(ChannelExecutionContext context, PreparedChannelRefund refund) {
        return queryRefund(context, refund);
    }

    private Map<String, String> notification(ChannelExecutionContext context, ChannelNotificationInput input) {
        if (!"application/x-www-form-urlencoded"
                .equalsIgnoreCase(input.contentType().split(";", 2)[0].trim())) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var data = client.verify(client.account(context), input.body());
        match(data, "respCode", "00");
        return data;
    }

    @Override
    public ChannelNotificationHint identify(ChannelExecutionContext context, ChannelNotificationInput input) {
        return new ChannelNotificationHint(AcpClient.parse(input.body()).get("orderId"));
    }

    @Override
    public VerifiedChannelNotification verify(
            ChannelExecutionContext context, ChannelPaymentTarget target, ChannelNotificationInput input) {
        var data = notification(context, input);
        String order = target.identity().channelRequestNo();
        match(data, "orderId", order);
        match(data, "txnTime", order.substring(0, 14));
        match(data, "bizType", product(order));
        String number = transaction(data, target.amount().getCent(), "01", subtype(target.method()));
        return new VerifiedChannelNotification(target.identity(), target.amount(), number, number, "00", proof(data));
    }

    @Override
    public ChannelRefundNotificationHint identifyRefund(
            ChannelExecutionContext context, ChannelNotificationInput input) {
        var data = AcpClient.parse(input.body());
        return new ChannelRefundNotificationHint(data.get("reqReserved"), data.get("orderId"));
    }

    @Override
    public VerifiedChannelRefundNotification verifyRefund(
            ChannelExecutionContext context, PreparedChannelRefund target, ChannelNotificationInput input) {
        var data = notification(context, input);
        match(data, "orderId", target.channelRefundNo());
        match(data, "txnTime", target.channelRefundNo().substring(0, 14));
        match(data, "reqReserved", target.original().channelRequestNo());
        match(data, "origQryId", target.originalChannelTransactionNo());
        String number = transaction(data, target.amount().getCent(), "04", "00");
        return new VerifiedChannelRefundNotification(target, number, number, "00", proof(data));
    }

    @Override
    public ChannelNotificationAcknowledgement acknowledgement(PaymentBrand brand, boolean accepted) {
        if (brand != channel()) throw new CommonException(INVALID_ARGUMENT);
        return new ChannelNotificationAcknowledgement(
                accepted ? 200 : 500, "text/plain;charset=UTF-8", accepted ? "ok" : "failure");
    }
}
