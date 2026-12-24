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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.money.Money;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.channel.wechat.config.WechatCodepayProperties;
import io.github.loadup.payment.channel.wechat.protocol.WechatV2Client;
import io.github.loadup.payment.channel.wechat.protocol.WechatV2Method;
import io.github.loadup.payment.channel.wechat.protocol.WechatV2VerifiedResponse;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelPaymentCodeInput;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRequest;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.ChannelPaymentValidation;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.PreparedChannelPayment;
import io.github.loadup.payment.execution.model.WechatAccountIdentity;
import io.github.loadup.payment.execution.model.WechatCodepaySignal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class WechatCodepayAdapterTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-27T03:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private final WechatV2Client client = mock(WechatV2Client.class);
    private final WechatPaymentAdapter queries = mock(WechatPaymentAdapter.class);
    private final WechatCodepayProperties properties =
            new WechatCodepayProperties(Map.of("binding", "203.0.113.10"), Set.of("binding"));
    private final WechatCodepayAdapter adapter = new WechatCodepayAdapter(client, queries, properties, CLOCK);

    @Test
    void directAndPartnerKeepVerifiedV2SuccessForCheckpointBeforeQuery() {
        for (boolean partner : List.of(false, true)) {
            var context = context(partner);
            var request = request(
                    context,
                    "123456789012345678",
                    1250,
                    "Original meal",
                    OffsetDateTime.now(CLOCK).plusHours(1));
            var fields = response(context, "SUCCESS");
            fields.put("out_trade_no", "original_01");
            fields.put("transaction_id", "4200000000001");
            fields.put("total_fee", "1250");
            fields.put("fee_type", "CNY");
            fields.put("trade_type", "MICROPAY");
            var verified = new WechatV2VerifiedResponse(WechatV2Method.MICROPAY, fields, "a".repeat(64));
            when(client.call(eq(context.binding()), eq(WechatV2Method.MICROPAY), anyMap()))
                    .thenReturn(verified);
            adapter.validate(context, validation(request));
            var result = adapter.submit(context, request);
            assertEquals(
                    WechatCodepaySignal.WECHAT_CODEPAY_SUCCESS_NOTICE.name(),
                    result.observation().receiptKey());
            assertEquals("4200000000001", result.observation().channelTransactionNo());
            verifyNoInteractions(queries);
            assertNull(result.action());
            var body = ArgumentCaptor.forClass(Map.class);
            verify(client).call(eq(context.binding()), eq(WechatV2Method.MICROPAY), body.capture());
            assertEquals("wx-main", body.getValue().get("appid"));
            assertEquals("1900000001", body.getValue().get("mch_id"));
            assertEquals(partner ? "1900000002" : null, body.getValue().get("sub_mch_id"));
            assertEquals(partner ? "wx-sub" : null, body.getValue().get("sub_appid"));
            assertEquals("original_01", body.getValue().get("out_trade_no"));
            assertEquals("1250", body.getValue().get("total_fee"));
            assertEquals("123456789012345678", body.getValue().get("auth_code"));
            assertEquals("203.0.113.10", body.getValue().get("spbill_create_ip"));
            assertEquals("20261027120000", body.getValue().get("time_expire"));
            assertEquals("HMAC-SHA256", body.getValue().get("sign_type"));
            assertFalse(body.getValue().containsKey("notify_url"));
            clearInvocations(client, queries);
        }
    }

    @Test
    void signedUserPayingIsPendingAndOtherBusinessErrorsNeverReleaseCapacity() {
        var context = context(false);
        var request = request(
                context,
                "123456789012345678",
                1250,
                "Meal",
                OffsetDateTime.now(CLOCK).plusHours(1));
        for (String error : List.of("USERPAYING", "SYSTEMERROR", "BANKERROR", "OUT_TRADE_NO_USED", "UNRECOGNIZED")) {
            var fields = response(context, "FAIL");
            fields.put("err_code", error);
            when(client.call(any(), any(), anyMap()))
                    .thenReturn(new WechatV2VerifiedResponse(WechatV2Method.MICROPAY, fields, "a".repeat(64)));
            var result = adapter.submit(context, request);
            assertEquals(
                    error.equals("USERPAYING")
                            ? ChannelPaymentOutcome.Kind.ACCEPTED
                            : ChannelPaymentOutcome.Kind.UNKNOWN,
                    result.observation().kind());
            assertEquals(
                    PaymentObservation.Source.SUBMIT_RESPONSE,
                    result.observation().source());
            assertNull(result.observation().succeededAt());
            assertNull(result.action());
        }
        verifyNoInteractions(queries);
    }

    @Test
    void rejectionWithoutOrderNeedsSignedOriginalLookupAndPaidErrorOnlyQueries() {
        var context = context(false);
        var request = request(
                context,
                "123456789012345678",
                1250,
                "Meal",
                OffsetDateTime.now(CLOCK).plusHours(1));
        var original = request.payment();
        var fields = response(context, "FAIL");
        fields.put("err_code", "AUTHCODEEXPIRE");
        var expired = new WechatV2VerifiedResponse(WechatV2Method.MICROPAY, fields, "a".repeat(64));
        fields.put("err_code", "ORDERPAID");
        var paid = new WechatV2VerifiedResponse(WechatV2Method.MICROPAY, fields, "b".repeat(64));
        when(client.call(any(), any(), anyMap())).thenReturn(expired, expired, paid);
        var unknown = new PaymentObservation(
                original.identity(),
                ChannelPaymentOutcome.Kind.UNKNOWN,
                original.amount(),
                null,
                null,
                PaymentObservation.Source.QUERY_RESPONSE,
                "query",
                "c".repeat(64));
        var missing = WechatCodepaySignal.WECHAT_CODEPAY_NOT_FOUND.mark(unknown);
        when(queries.query(
                        context,
                        ChannelPaymentTarget.forQuery(original.identity(), original.amount(), original.method())))
                .thenReturn(unknown, missing, missing);
        assertSame(unknown, adapter.submit(context, request).observation());
        assertEquals(
                ChannelPaymentOutcome.Kind.NO_COLLECTION,
                adapter.submit(context, request).observation().kind());
        assertEquals(
                WechatCodepaySignal.WECHAT_CODEPAY_ALREADY_PAID.name(),
                adapter.submit(context, request).observation().receiptKey());
    }

    @Test
    void signedOrderBoundRejectionIsFinalButCannotContainCollectionFields() {
        var context = context(true);
        var request = request(
                context,
                "123456789012345678",
                1250,
                "Meal",
                OffsetDateTime.now(CLOCK).plusHours(1));
        var fields = response(context, "FAIL");
        fields.put("err_code", "AUTHCODEEXPIRE");
        fields.put("out_trade_no", "original_01");
        var rejection = new WechatV2VerifiedResponse(WechatV2Method.MICROPAY, fields, "a".repeat(64));
        fields.put("transaction_id", "123");
        when(client.call(any(), any(), anyMap()))
                .thenReturn(rejection, new WechatV2VerifiedResponse(WechatV2Method.MICROPAY, fields, "b".repeat(64)));
        var result = adapter.submit(context, request).observation();
        assertEquals(ChannelPaymentOutcome.Kind.NO_COLLECTION, result.kind());
        assertEquals(PaymentObservation.Source.SUBMIT_RESPONSE, result.source());
        assertThrows(CommonException.class, () -> adapter.submit(context, request));
        verifyNoInteractions(queries);
    }

    @Test
    void bindingWithoutExplicitReversalCapabilityCannotDebit() {
        var disabled = new WechatCodepayAdapter(
                client, queries, new WechatCodepayProperties(properties.serverIps(), null), CLOCK);
        var context = context(false);
        var request = request(
                context,
                "123456789012345678",
                1250,
                "Meal",
                OffsetDateTime.now(CLOCK).plusHours(1));
        assertThrows(CommonException.class, () -> disabled.validate(context, validation(request)));
        verifyNoInteractions(client, queries);
    }

    @Test
    void validationRejectsInvalidCodeV2TextAmountAndMissingServerIpBeforeAnyIo() {
        var context = context(false);
        var until = OffsetDateTime.now(CLOCK).plusHours(1);
        for (var invalid : List.of(
                request(context, "163456789012345678", 1250, "Meal", until),
                request(context, "12345678901234567", 1250, "Meal", until),
                request(context, "123456789012345678", (long) Integer.MAX_VALUE + 1, "Meal", until),
                request(context, "123456789012345678", 1250, "Meal \uD83D\uDE00", until),
                request(
                        context,
                        "123456789012345678",
                        1250,
                        "Meal",
                        OffsetDateTime.now(CLOCK).plusSeconds(59)))) {
            assertThrows(CommonException.class, () -> adapter.validate(context, validation(invalid)));
        }
        var missing = new WechatCodepayAdapter(
                client, queries, new WechatCodepayProperties(Map.of(), Set.of("binding")), CLOCK);
        assertThrows(
                CommonException.class,
                () -> missing.validate(
                        context, validation(request(context, "123456789012345678", 1250, "Meal", until))));
        verifyNoInteractions(client, queries);
    }

    @Test
    void wrongSubMerchantAndInvalidTransactionNumberAreRejected() {
        var context = context(true);
        var request = request(
                context,
                "123456789012345678",
                1250,
                "Meal",
                OffsetDateTime.now(CLOCK).plusHours(1));
        var fields = response(context, "FAIL");
        fields.put("sub_mch_id", "1900000003");
        when(client.call(any(), any(), anyMap()))
                .thenReturn(new WechatV2VerifiedResponse(WechatV2Method.MICROPAY, fields, "a".repeat(64)));
        assertThrows(CommonException.class, () -> adapter.submit(context, request));
        verifyNoInteractions(queries);
        fields = response(context, "SUCCESS");
        fields.put("out_trade_no", "original_01");
        fields.put("transaction_id", "incorrect-id");
        fields.put("total_fee", "1250");
        fields.put("trade_type", "MICROPAY");
        when(client.call(any(), any(), anyMap()))
                .thenReturn(new WechatV2VerifiedResponse(WechatV2Method.MICROPAY, fields, "a".repeat(64)));
        assertThrows(CommonException.class, () -> adapter.submit(context, request));
    }

    private ChannelExecutionContext context(boolean partner) {
        return new ChannelExecutionContext(new ChannelBindingRevision(
                "binding",
                "merchant",
                PaymentBrand.WECHAT,
                partner ? AccessMode.SERVICE_PROVIDER : AccessMode.DIRECT,
                "a".repeat(64),
                "credential",
                "v1",
                new WechatAccountIdentity(
                        "wx-main", "1900000001", partner ? "wx-sub" : null, partner ? "1900000002" : null),
                Set.of(PaymentMethod.PAYMENT_CODE)));
    }

    private ChannelPaymentRequest request(
            ChannelExecutionContext context, String code, long amount, String subject, OffsetDateTime until) {
        var identity = new ChannelPaymentIdentity(
                "payment",
                "attempt",
                PaymentBrand.WECHAT,
                context.binding().id(),
                context.binding().accountScopeHash(),
                "original_01");
        return new ChannelPaymentRequest(
                new PreparedChannelPayment(
                        identity, Money.ofMinor(amount, "CNY"), PaymentMethod.PAYMENT_CODE, 1, "input"),
                subject,
                until,
                new ChannelPaymentCodeInput(code));
    }

    private ChannelPaymentValidation validation(ChannelPaymentRequest request) {
        return new ChannelPaymentValidation(
                request.payment().identity(),
                request.payment().amount(),
                request.payment().method(),
                request.subject(),
                request.payableUntil(),
                request.input());
    }

    private TreeMap<String, String> response(ChannelExecutionContext context, String result) {
        var account = (WechatAccountIdentity) context.binding().identity();
        var fields = new TreeMap<>(Map.of(
                "return_code",
                "SUCCESS",
                "result_code",
                result,
                "appid",
                account.appId(),
                "mch_id",
                account.merchantId()));
        if (account.subMerchantId() != null) {
            fields.put("sub_mch_id", account.subMerchantId());
        }
        if (account.subAppId() != null) {
            fields.put("sub_appid", account.subAppId());
        }
        return fields;
    }
}
