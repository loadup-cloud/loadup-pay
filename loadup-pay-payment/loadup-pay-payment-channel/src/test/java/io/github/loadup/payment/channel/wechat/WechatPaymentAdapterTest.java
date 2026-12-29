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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.channel.wechat.protocol.WechatMethod;
import io.github.loadup.payment.channel.wechat.protocol.WechatProtocolClient;
import io.github.loadup.payment.channel.wechat.protocol.WechatVerifiedResponse;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.PaymentCloseReview;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.WechatAccountIdentity;
import io.github.loadup.payment.execution.model.WechatCodepaySignal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class WechatPaymentAdapterTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-24T03:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private static final Money AMOUNT = Money.ofMinor(1250, "CNY");
    private final WechatProtocolClient client = mock(WechatProtocolClient.class);
    private final WechatPaymentAdapter adapter =
            new WechatPaymentAdapter(client, JsonMapper.builder().build(), CLOCK);
    private final ChannelPaymentIdentity identity = new ChannelPaymentIdentity(
            "payment", "attempt", PaymentBrand.WECHAT, "binding", "a".repeat(64), "original_01");
    private final ChannelPaymentTarget target =
            new ChannelPaymentTarget(identity, AMOUNT, OffsetDateTime.now(CLOCK), PaymentMethod.JSAPI);
    private final ChannelExecutionContext context = new ChannelExecutionContext(new ChannelBindingRevision(
            "binding",
            "merchant",
            PaymentBrand.WECHAT,
            AccessMode.SERVICE_PROVIDER,
            "a".repeat(64),
            "credential",
            "v1",
            new WechatAccountIdentity("wx-provider", "1900000001", "wx-sub-app", "1900000002"),
            Set.of(PaymentMethod.JSAPI)));

    @Test
    void onlyExpiredCloseEscalatesMissingOrder() {
        when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(query(404, "{\"code\":\"ORDER_NOT_EXIST\"}"));
        var pending =
                new ChannelPaymentTarget(identity, AMOUNT, target.payableUntil().plusSeconds(1), target.method());
        assertTrue(PaymentCloseReview.from(adapter.close(context, pending)).isEmpty());
        assertTrue(PaymentCloseReview.from(adapter.query(context, target)).isEmpty());
        var result = adapter.close(context, target);
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, result.kind());
        assertEquals(
                PaymentCloseReview.WECHAT_EXPIRED_NOT_FOUND,
                PaymentCloseReview.from(result).orElseThrow());
    }

    @Test
    void successAndRefundPreserveGrossAmountAndOriginalSuccessTime() {
        for (String state : List.of("SUCCESS", "REFUND")) {
            when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                    .thenReturn(query(200, body(state)));
            var result = adapter.query(context, target);
            assertEquals(ChannelPaymentOutcome.Kind.SUCCEEDED, result.kind());
            assertEquals(AMOUNT, result.amount());
            assertEquals("wx-transaction", result.channelTransactionNo());
            assertEquals(LocalDateTime.of(2026, 10, 24, 11, 0), result.succeededAt());
        }
        verify(client, times(2))
                .call(
                        eq(context.binding()),
                        eq(WechatMethod.PARTNER_QUERY),
                        eq(Map.of("out_trade_no", "original_01")),
                        eq(Map.of("sp_mchid", List.of("1900000001"), "sub_mchid", List.of("1900000002"))),
                        isNull());
    }

    @Test
    void rejectsAccountOrderOrGrossAmountMismatchAndFloatingPointTotals() {
        var original = body("SUCCESS");
        for (String changed : List.of(
                original.replace("1900000002", "1900000003"),
                original.replace("wx-sub-app", "wrong-app"),
                original.replace("original_01", "wrong-order"),
                original.replace("1250", "1000"),
                original.replace("1250", "1250.0"))) {
            when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                    .thenReturn(query(200, changed));
            assertThrows(CommonException.class, () -> adapter.query(context, target));
        }
    }

    @Test
    void closedAndNotFoundRemainUnknownAndRecoveryOnlyQueriesOriginalOrder() {
        when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(query(200, body("CLOSED")), query(404, "{\"code\":\"ORDER_NOT_EXIST\"}"));
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                adapter.query(context, target).kind());
        var result = adapter.recover(
                context,
                new ChannelPaymentRecovery(
                        identity,
                        AMOUNT,
                        PaymentMethod.JSAPI,
                        1,
                        OffsetDateTime.now(CLOCK).plusHours(1)));
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, result.observation().kind());
        assertNull(result.action());
        verify(client, times(2)).call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull());
        verifyNoMoreInteractions(client);
    }

    @Test
    void onlySignedCloseAcknowledgementAfterOriginalPendingQueryProvesNoCollection() {
        when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(query(200, body("NOTPAY")));
        when(client.call(any(), eq(WechatMethod.PARTNER_CLOSE), anyMap(), anyMap(), anyString()))
                .thenReturn(new WechatVerifiedResponse(WechatMethod.PARTNER_CLOSE, 204, "", "b".repeat(64)));
        var result = adapter.close(context, target);
        assertEquals(ChannelPaymentOutcome.Kind.NO_COLLECTION, result.kind());
        assertEquals(PaymentObservation.Source.CLOSE_RESPONSE, result.source());
        assertNotEquals("b".repeat(64), result.sourceDigest());
        var sent = ArgumentCaptor.forClass(String.class);
        verify(client)
                .call(
                        eq(context.binding()),
                        eq(WechatMethod.PARTNER_CLOSE),
                        eq(Map.of("out_trade_no", "original_01")),
                        eq(Map.of()),
                        sent.capture());
        assertEquals(
                Map.of("sp_mchid", "1900000001", "sub_mchid", "1900000002"),
                JsonMapper.builder().build().readValue(sent.getValue(), Map.class));
    }

    @Test
    void micropayOrMismatchedProductNeverUsesTheUnpaidCloseOrInventsAnUncollectedResult() {
        for (String changed : List.of(
                body("USERPAYING").replace("JSAPI", "MICROPAY"), body("NOTPAY").replace("JSAPI", "MWEB"))) {
            when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                    .thenReturn(query(200, changed));
            var result = adapter.close(context, target);
            assertEquals(ChannelPaymentOutcome.Kind.ACCEPTED, result.kind());
            assertEquals(PaymentObservation.Source.QUERY_RESPONSE, result.source());
        }
        verify(client, never()).call(any(), eq(WechatMethod.PARTNER_CLOSE), anyMap(), anyMap(), anyString());
    }

    @Test
    void closeRaceRequeriesInsteadOfTreatingErrorAsAnUnpaidProof() {
        when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(query(200, body("USERPAYING")), query(200, body("SUCCESS")));
        when(client.call(any(), eq(WechatMethod.PARTNER_CLOSE), anyMap(), anyMap(), anyString()))
                .thenReturn(new WechatVerifiedResponse(
                        WechatMethod.PARTNER_CLOSE, 400, "{\"code\":\"ORDERPAID\"}", "b".repeat(64)));
        assertEquals(
                ChannelPaymentOutcome.Kind.SUCCEEDED,
                adapter.close(context, target).kind());
        verify(client, times(2)).call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull());
    }

    @Test
    void lostPartnerCloseResponseCanBeReconfirmedAfterRestartWithoutAnotherSubmission() {
        var closed = query(200, unpaid("CLOSED"));
        when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(query(200, unpaid("NOTPAY")), closed);
        var ack = new WechatVerifiedResponse(WechatMethod.PARTNER_CLOSE, 204, "", "e".repeat(64));
        when(client.call(any(), eq(WechatMethod.PARTNER_CLOSE), anyMap(), anyMap(), anyString()))
                .thenThrow(new IllegalStateException("response lost"))
                .thenReturn(ack);
        assertThrows(IllegalStateException.class, () -> adapter.close(context, target));

        var restarted = new WechatPaymentAdapter(client, JsonMapper.builder().build(), CLOCK);
        var proof = restarted.close(context, target);
        assertEquals(ChannelPaymentOutcome.Kind.NO_COLLECTION, proof.kind());
        assertEquals(PaymentObservation.Source.CLOSE_RESPONSE, proof.source());
        assertEquals(
                DigestUtils.sha256("wechat-reconfirmed-close-v1|" + closed.sourceDigest() + "|" + ack.sourceDigest()),
                proof.sourceDigest());
        var sent = ArgumentCaptor.forClass(String.class);
        verify(client, times(2))
                .call(
                        eq(context.binding()),
                        eq(WechatMethod.PARTNER_CLOSE),
                        eq(Map.of("out_trade_no", "original_01")),
                        eq(Map.of()),
                        sent.capture());
        for (var payload : sent.getAllValues()) {
            assertEquals(
                    Map.of("sp_mchid", "1900000001", "sub_mchid", "1900000002"),
                    JsonMapper.builder().build().readValue(payload, Map.class));
        }
        verify(client, times(2)).call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull());
        verifyNoMoreInteractions(client);
    }

    private ChannelExecutionContext directH5() {
        return new ChannelExecutionContext(new ChannelBindingRevision(
                "binding",
                "merchant",
                PaymentBrand.WECHAT,
                AccessMode.DIRECT,
                "a".repeat(64),
                "credential",
                "v1",
                new WechatAccountIdentity("wx-app", "1900000001", null, null),
                Set.of(PaymentMethod.H5)));
    }

    @Test
    void expiredDirectH5EscalatesOnlyConfirmedNotFound() {
        var direct = directH5();
        var expired = new ChannelPaymentTarget(identity, AMOUNT, target.payableUntil(), PaymentMethod.H5);
        when(client.call(any(), eq(WechatMethod.DIRECT_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(
                        new WechatVerifiedResponse(
                                WechatMethod.DIRECT_QUERY, 404, "{\"code\":\"OTHER\"}", "a".repeat(64)),
                        new WechatVerifiedResponse(
                                WechatMethod.DIRECT_QUERY, 404, "{\"code\":\"ORDER_NOT_EXIST\"}", "b".repeat(64)));
        assertTrue(PaymentCloseReview.from(adapter.close(direct, expired)).isEmpty());
        var result = adapter.close(direct, expired);
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, result.kind());
        assertEquals(
                PaymentCloseReview.WECHAT_EXPIRED_NOT_FOUND,
                PaymentCloseReview.from(result).orElseThrow());
    }

    @Test
    void directH5UsesFrozenMethodWhenClosedQueryOmitsTradeType() {
        var direct = directH5();
        var payload = """
                {"appid":"wx-app","mchid":"1900000001","out_trade_no":"original_01",
                 "trade_state":"CLOSED","amount":{"total":1250,"currency":"CNY"}}
                """;
        when(client.call(any(), eq(WechatMethod.DIRECT_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(new WechatVerifiedResponse(
                        WechatMethod.DIRECT_QUERY, 200, payload, DigestUtils.sha256(payload)));
        when(client.call(
                        eq(direct.binding()),
                        eq(WechatMethod.DIRECT_CLOSE),
                        eq(Map.of("out_trade_no", "original_01")),
                        eq(Map.of()),
                        eq("{\"mchid\":\"1900000001\"}")))
                .thenReturn(new WechatVerifiedResponse(WechatMethod.DIRECT_CLOSE, 204, "", "a".repeat(64)));
        var result = adapter.close(
                direct, new ChannelPaymentTarget(identity, AMOUNT, target.payableUntil(), PaymentMethod.H5));
        assertEquals(ChannelPaymentOutcome.Kind.NO_COLLECTION, result.kind());
    }

    @Test
    void closedNeedsTheOriginalProductAndNoConflictingPaymentFacts() {
        for (String payload : List.of(
                body("CLOSED"),
                unpaid("CLOSED").replace("JSAPI", "MICROPAY"),
                unpaid("CLOSED").replace("JSAPI", "MWEB"),
                unpaid("CLOSED").replace("\"total\"", "\"payer_total\":10,\"total\""),
                unpaid("CLOSED").replace("\"amount\"", "\"success_time\":\"2026-10-24T03:00:00Z\",\"amount\""),
                unpaid("REVOKED"),
                unpaid("PAYERROR"))) {
            when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                    .thenReturn(query(200, payload));
            assertEquals(
                    ChannelPaymentOutcome.Kind.UNKNOWN,
                    adapter.close(context, target).kind());
        }
        when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(query(200, unpaid("CLOSED")));
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                adapter.close(context, new ChannelPaymentTarget(identity, AMOUNT))
                        .kind());
        assertThrows(
                CommonException.class,
                () -> adapter.close(
                        context,
                        new ChannelPaymentTarget(identity, AMOUNT, target.payableUntil(), PaymentMethod.PAYMENT_CODE)));
        verify(client, never()).call(any(), eq(WechatMethod.PARTNER_CLOSE), anyMap(), anyMap(), anyString());
    }

    @Test
    void malformedRepeatAcknowledgementsCannotReleaseFunds() {
        when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(query(200, unpaid("CLOSED")));
        when(client.call(any(), eq(WechatMethod.PARTNER_CLOSE), anyMap(), anyMap(), anyString()))
                .thenReturn(
                        new WechatVerifiedResponse(WechatMethod.PARTNER_CLOSE, 204, "{}", "a".repeat(64)),
                        new WechatVerifiedResponse(WechatMethod.DIRECT_CLOSE, 204, "", "a".repeat(64)),
                        new WechatVerifiedResponse(WechatMethod.PARTNER_CLOSE, 204, "", null));
        for (int i = 0; i < 3; i++) {
            assertThrows(CommonException.class, () -> adapter.close(context, target));
        }
    }

    @Test
    void repeatCloseErrorStillRequiresRequeryAndNeverProvesNonCollection() {
        var closed = query(200, unpaid("CLOSED"));
        when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(closed, closed, closed, query(200, body("SUCCESS")));
        when(client.call(any(), eq(WechatMethod.PARTNER_CLOSE), anyMap(), anyMap(), anyString()))
                .thenReturn(new WechatVerifiedResponse(
                        WechatMethod.PARTNER_CLOSE, 400, "{\"code\":\"ORDER_CLOSED\"}", "d".repeat(64)));
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                adapter.close(context, target).kind());
        assertEquals(
                ChannelPaymentOutcome.Kind.SUCCEEDED,
                adapter.close(context, target).kind());
        verify(client, times(2)).call(any(), eq(WechatMethod.PARTNER_CLOSE), anyMap(), anyMap(), anyString());
    }

    private ChannelExecutionContext codepay(boolean partner) {
        var account =
                partner ? context.binding().identity() : new WechatAccountIdentity("wx-app", "1900000001", null, null);
        return new ChannelExecutionContext(new ChannelBindingRevision(
                "binding",
                "merchant",
                PaymentBrand.WECHAT,
                partner ? AccessMode.SERVICE_PROVIDER : AccessMode.DIRECT,
                "a".repeat(64),
                "credential",
                "v1",
                account,
                Set.of(PaymentMethod.PAYMENT_CODE)));
    }

    @Test
    void partnerReversalRequiresAnIntentAndDoesNotItselfProveNoCollection() {
        var partner = codepay(true);
        var code = new ChannelPaymentTarget(identity, AMOUNT, target.payableUntil(), PaymentMethod.PAYMENT_CODE);
        when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(query(200, unpaid("USERPAYING").replace("JSAPI", "MICROPAY")));
        var ack = """
                {"sp_mchid":"1900000001","sub_mchid":"1900000002","out_trade_no":"original_01"}
                """;
        var intents = new ArrayList<PaymentObservation>();
        when(client.call(
                        eq(partner.binding()),
                        eq(WechatMethod.PARTNER_REVERSE),
                        eq(Map.of("out_trade_no", "original_01")),
                        eq(Map.of()),
                        anyString()))
                .thenAnswer(call -> {
                    assertEquals(1, intents.size());
                    assertEquals(
                            WechatCodepaySignal.WECHAT_REVERSE_INTENT.name(),
                            intents.getFirst().receiptKey());
                    return new WechatVerifiedResponse(WechatMethod.PARTNER_REVERSE, 200, ack, DigestUtils.sha256(ack));
                });
        var response = adapter.reverse(partner, code, intents::add, true);
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, response.kind());
        assertEquals(WechatCodepaySignal.WECHAT_REVERSE_ACK.name(), response.receiptKey());
        verify(client, never()).call(any(), eq(WechatMethod.PARTNER_CLOSE), anyMap(), anyMap(), anyString());
    }

    @Test
    void directMissingTradeCannotReleaseAndWrongReversalAccountIsRejected() {
        var direct = codepay(false);
        var code = new ChannelPaymentTarget(identity, AMOUNT, target.payableUntil(), PaymentMethod.PAYMENT_CODE);
        when(client.call(any(), eq(WechatMethod.DIRECT_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(new WechatVerifiedResponse(
                        WechatMethod.DIRECT_QUERY, 404, "{\"code\":\"ORDER_NOT_EXIST\"}", "a".repeat(64)));
        var bad = "{\"mchid\":\"wrong\",\"out_trade_no\":\"original_01\"}";
        when(client.call(any(), eq(WechatMethod.DIRECT_REVERSE), anyMap(), anyMap(), anyString()))
                .thenReturn(new WechatVerifiedResponse(WechatMethod.DIRECT_REVERSE, 200, bad, DigestUtils.sha256(bad)));
        assertEquals(
                WechatCodepaySignal.WECHAT_REVERSE_UNRESOLVED.name(),
                adapter.reverse(
                                direct,
                                code,
                                ignored -> {
                                    throw new AssertionError();
                                },
                                false)
                        .receiptKey());
        assertThrows(CommonException.class, () -> adapter.reverse(direct, code, ignored -> {}, true));
        verify(client, times(1)).call(any(), eq(WechatMethod.DIRECT_REVERSE), anyMap(), anyMap(), anyString());
    }

    @Test
    void codepaySuccessAndReversalWithFundsAreDistinctAndNeitherCallsReverse() {
        var partner = codepay(true);
        var code = new ChannelPaymentTarget(identity, AMOUNT, target.payableUntil(), PaymentMethod.PAYMENT_CODE);
        when(client.call(any(), eq(WechatMethod.PARTNER_QUERY), anyMap(), anyMap(), isNull()))
                .thenReturn(
                        query(200, body("SUCCESS").replace("JSAPI", "MICROPAY")),
                        query(200, body("REVOKED").replace("JSAPI", "MICROPAY")),
                        query(200, unpaid("REVOKED").replace("JSAPI", "MICROPAY")),
                        query(200, unpaid("CLOSED").replace("JSAPI", "MICROPAY")));
        assertEquals(
                ChannelPaymentOutcome.Kind.SUCCEEDED,
                adapter.reverse(partner, code, ignored -> {}, true).kind());
        assertEquals(
                ChannelPaymentOutcome.Kind.CLOSED_WITH_FUNDS_RETURNED,
                adapter.reverse(partner, code, ignored -> {}, true).kind());
        assertEquals(
                WechatCodepaySignal.WECHAT_REVERSE_FUNDS_REVIEW.name(),
                adapter.query(partner, code).receiptKey());
        assertEquals(
                WechatCodepaySignal.WECHAT_REVERSE_CLOSED_UNPAID.name(),
                adapter.query(partner, code).receiptKey());
        verify(client, never()).call(any(), eq(WechatMethod.PARTNER_REVERSE), anyMap(), anyMap(), anyString());
    }

    private String unpaid(String state) {
        return """
                {"sp_appid":"wx-provider","sp_mchid":"1900000001","sub_appid":"wx-sub-app","sub_mchid":"1900000002",
                 "trade_type":"JSAPI","out_trade_no":"original_01","trade_state":"%s","amount":{"total":1250,"currency":"CNY"}}
                """.formatted(state);
    }

    private String body(String state) {
        return "{\"sp_appid\":\"wx-provider\",\"sp_mchid\":\"1900000001\",\"sub_appid\":\"wx-sub-app\",\"sub_mchid\":\"1900000002\","
                + "\"trade_type\":\"JSAPI\",\"out_trade_no\":\"original_01\",\"trade_state\":\""
                + state
                + "\",\"transaction_id\":\"wx-transaction\","
                + "\"success_time\":\"2026-10-24T03:00:00Z\",\"amount\":{\"total\":1250,\"payer_total\":1000,\"currency\":\"CNY\"}}";
    }

    private WechatVerifiedResponse query(int status, String body) {
        return new WechatVerifiedResponse(WechatMethod.PARTNER_QUERY, status, body, DigestUtils.sha256(body));
    }
}
