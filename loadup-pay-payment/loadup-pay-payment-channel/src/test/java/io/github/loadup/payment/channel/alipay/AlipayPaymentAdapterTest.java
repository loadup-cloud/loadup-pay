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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.channel.alipay.protocol.AlipayMethod;
import io.github.loadup.payment.channel.alipay.protocol.AlipayProtocolClient;
import io.github.loadup.payment.channel.alipay.protocol.AlipayVerifiedExchange;
import io.github.loadup.payment.channel.alipay.protocol.AlipayVerifiedResponse;
import io.github.loadup.payment.execution.model.AlipayAccountIdentity;
import io.github.loadup.payment.execution.model.AlipayJsapiChannelAction;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.PaymentCloseReview;
import io.github.loadup.payment.execution.model.PaymentObservation;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

class AlipayPaymentAdapterTest {
    private static final Consumer<PaymentObservation> BEFORE_CLOSE = ignored -> {};
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-23T10:11:12Z"), ZoneOffset.UTC);
    private static final Money AMOUNT = Money.ofMinor(125_000, "CNY");
    private static final String HASH = "a".repeat(64);
    private static final String ORDER_NO = "payment-request-18";
    private static final String TRADE_NO = "ali-trade-18";

    private final AlipayProtocolClient client = mock(AlipayProtocolClient.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final AlipayPaymentAdapter adapter = new AlipayPaymentAdapter(client, json, CLOCK, false);
    private final ChannelExecutionContext direct = context(
            "revision-1", HASH, AccessMode.DIRECT, new AlipayAccountIdentity("app", "seller", null, null, null));
    private final ChannelPaymentIdentity identity = identity("revision-1", HASH);
    private final ChannelPaymentTarget target = new ChannelPaymentTarget(identity, AMOUNT);

    private static String query(String status) {
        return "{\"code\":\"10000\",\"out_trade_no\":\""
                + ORDER_NO
                + "\",\"total_amount\":\"1250.00\","
                + "\"trade_no\":\""
                + TRADE_NO
                + "\",\"trade_status\":\""
                + status
                + "\"}";
    }

    private static String paid(String status, String sendPayDate, String currency) {
        var payload = "{\"code\":\"10000\",\"out_trade_no\":\""
                + ORDER_NO
                + "\",\"total_amount\":\"1250.00\","
                + "\"trade_no\":\""
                + TRADE_NO
                + "\",\"trade_status\":\""
                + status
                + "\"";
        if (currency != null) {
            payload += ",\"trans_currency\":\"" + currency + "\"";
        }
        if (sendPayDate != null) {
            payload += ",\"send_pay_date\":\"" + sendPayDate + "\"";
        }
        return payload + "}";
    }

    private static AlipayVerifiedResponse verified(AlipayMethod method, String payload) {
        return new AlipayVerifiedResponse(method, payload, DigestUtils.sha256(payload));
    }

    private static ChannelExecutionContext context(
            String revision, String hash, AccessMode mode, AlipayAccountIdentity account) {
        return context(revision, hash, mode, account, Set.of(PaymentMethod.PAYMENT_CODE));
    }

    private static ChannelExecutionContext context(
            String revision,
            String hash,
            AccessMode mode,
            AlipayAccountIdentity account,
            Set<PaymentMethod> capabilities) {
        var binding = new ChannelBindingRevision(
                revision, "merchant-1", PaymentBrand.ALIPAY, mode, hash, "credential-ref", "1", account, capabilities);
        return new ChannelExecutionContext(binding);
    }

    private static ChannelPaymentIdentity identity(String revision, String hash) {
        return new ChannelPaymentIdentity("payment-1", "attempt-1", PaymentBrand.ALIPAY, revision, hash, ORDER_NO);
    }

    @Test
    void queriesWaitingAndPaidTradesWithFrozenIdentityAmountAndBusinessTime() throws Exception {
        var waiting = query("WAIT_BUYER_PAY");
        stubQuery(waiting);
        var accepted = adapter.query(direct, target);
        assertEquals(ChannelPaymentOutcome.Kind.ACCEPTED, accepted.kind());
        assertEquals(identity, accepted.identity());
        assertEquals(AMOUNT, accepted.amount());
        assertEquals(TRADE_NO, accepted.channelTransactionNo());
        assertNull(accepted.succeededAt());
        var request = json.readValue(capturedRequest(AlipayMethod.QUERY), Map.class);
        assertEquals(Map.of("out_trade_no", ORDER_NO), request);

        var paid = paid("TRADE_SUCCESS", "2026-10-23 18:11:12", "CNY");
        stubQuery(paid);
        var succeeded = adapter.query(direct, target);
        assertEquals(ChannelPaymentOutcome.Kind.SUCCEEDED, succeeded.kind());
        assertEquals(identity, succeeded.identity());
        assertEquals(AMOUNT, succeeded.amount());
        assertEquals(TRADE_NO, succeeded.channelTransactionNo());
        assertEquals(LocalDateTime.parse("2026-10-23T10:11:12"), succeeded.succeededAt());

        stubQuery(paid("TRADE_FINISHED", "2026-10-23 18:11:12", "CNY"));
        assertEquals(
                ChannelPaymentOutcome.Kind.SUCCEEDED,
                adapter.query(direct, target).kind());
    }

    @Test
    void closedUnknownAndNotFoundTradesNeverProveNoCollection() {
        stubQuery(query("TRADE_CLOSED"));
        var closed = adapter.query(direct, target);
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, closed.kind());
        assertNotNull(closed.channelTransactionNo());

        stubQuery("{\"code\":\"10000\",\"out_trade_no\":\""
                + ORDER_NO
                + "\",\"total_amount\":\"1250.00\","
                + "\"trade_no\":\""
                + TRADE_NO
                + "\",\"trade_status\":\"SOMETHING_NEW\"}");
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                adapter.query(direct, target).kind());

        stubQuery("{\"code\":\"40004\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\"}");
        var missing = adapter.query(direct, target);
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, missing.kind());
        assertNull(missing.channelTransactionNo());
    }

    @Test
    void omittedCurrencyFollowsTheFrozenDirectH5AttemptAcrossQueryRecoveryAndClose() {
        var account = new AlipayAccountIdentity("app", "seller", null, null, null);
        var h5 = context("revision-1", HASH, AccessMode.DIRECT, account, Set.of(PaymentMethod.H5));
        var mixed = context(
                "revision-1",
                HASH,
                AccessMode.DIRECT,
                account,
                Set.of(PaymentMethod.H5, PaymentMethod.JSAPI, PaymentMethod.PAYMENT_CODE));
        var wap = ChannelPaymentTarget.forQuery(identity, AMOUNT, PaymentMethod.H5);
        for (var binding : List.of(h5, mixed)) {
            for (String status : List.of("TRADE_SUCCESS", "TRADE_FINISHED")) {
                stubQuery(paid(status, "2026-10-23 18:11:12", null), binding);
                var result = adapter.query(binding, wap);
                assertEquals(ChannelPaymentOutcome.Kind.SUCCEEDED, result.kind());
                assertEquals(AMOUNT, result.amount());
                assertEquals(TRADE_NO, result.channelTransactionNo());
                var recovered = adapter.recover(
                        binding,
                        recovery(PaymentMethod.H5, OffsetDateTime.now(CLOCK).plusHours(1)));
                assertEquals(result, recovered.observation());
                assertNull(recovered.action());
                assertEquals(result, adapter.close(binding, wap, BEFORE_CLOSE));
            }
            stubQuery(paid("TRADE_SUCCESS", "2026-10-23 18:11:12", "USD"), binding);
            assertThrows(CommonException.class, () -> adapter.query(binding, wap));
        }
        verify(client, never()).call(any(), eq(AlipayMethod.CLOSE), anyString(), any());
    }

    @Test
    void omittedCurrencyRequiresKnownH5MethodAndConsistentDirectBinding() {
        var account = new AlipayAccountIdentity("app", "seller", null, null, null);
        var mixed = context(
                "revision-1",
                HASH,
                AccessMode.DIRECT,
                account,
                Set.of(PaymentMethod.H5, PaymentMethod.JSAPI, PaymentMethod.PAYMENT_CODE));
        var provider = context(
                "revision-1",
                HASH,
                AccessMode.SERVICE_PROVIDER,
                new AlipayAccountIdentity("app", "seller", "operator-app", "authorization-ref", "3"),
                Set.of(PaymentMethod.H5));
        var withoutCurrency = paid("TRADE_SUCCESS", "2026-10-23 18:11:12", null);
        var onlyH5 = context("revision-1", HASH, AccessMode.DIRECT, account, Set.of(PaymentMethod.H5));
        stubQuery(withoutCurrency, onlyH5);
        assertThrows(CommonException.class, () -> adapter.query(onlyH5, target));
        stubQuery(withoutCurrency, mixed);
        assertThrows(CommonException.class, () -> adapter.query(mixed, target));
        for (var method : List.of(PaymentMethod.JSAPI, PaymentMethod.PAYMENT_CODE)) {
            var other = ChannelPaymentTarget.forQuery(identity, AMOUNT, method);
            assertThrows(CommonException.class, () -> adapter.query(mixed, other));
        }
        var wap = ChannelPaymentTarget.forQuery(identity, AMOUNT, PaymentMethod.H5);
        stubQuery(withoutCurrency, provider);
        assertThrows(CommonException.class, () -> adapter.query(provider, wap));
        stubQuery(withoutCurrency, direct);
        assertThrows(CommonException.class, () -> adapter.query(direct, wap));
    }

    @Test
    void rejectsMismatchedOrderAmountCurrencyAndMalformedSuccessFacts() {
        assertQueryRejected(paid("TRADE_SUCCESS", "2026-10-23 18:11:12", "CNY").replace(ORDER_NO, "other-order"));
        assertQueryRejected(paid("TRADE_SUCCESS", "2026-10-23 18:11:12", "CNY").replace("1250.00", "1249.99"));
        assertQueryRejected(paid("TRADE_SUCCESS", "2026-10-23 18:11:12", "USD"));
        assertQueryRejected(paid("TRADE_SUCCESS", null, "CNY"));
        assertQueryRejected(paid("TRADE_FINISHED", "not-a-time", "CNY"));
        assertQueryRejected("{\"code\":\"10000\",\"out_trade_no\":\""
                + ORDER_NO
                + "\",\"total_amount\":\"1250.00\",\"trade_status\":\"TRADE_SUCCESS\","
                + "\"send_pay_date\":\"2026-10-23 18:11:12\"}");
        assertQueryRejected("{\"code\":\"10000\",\"out_trade_no\":\""
                + ORDER_NO
                + "\",\"total_amount\":\"1250.00\",\"trade_no\":\""
                + TRADE_NO
                + "\",\"trade_status\":\"TRADE_SUCCESS\",\"send_pay_date\":\"2026-10-23 18:11:12\"}");
        assertQueryRejected("{\"code\":10000,\"out_trade_no\":\"" + ORDER_NO + "\"}");
        assertQueryRejected("{\"code\":\"10000\",\"out_trade_no\":\""
                + ORDER_NO
                + "\",\"total_amount\":1250.00,\"trade_no\":\""
                + TRADE_NO
                + "\",\"trade_status\":\"TRADE_SUCCESS\",\"send_pay_date\":\"2026-10-23 18:11:12\"}");
    }

    @Test
    void closeDoesNotCallProviderAfterPaidUnknownOrClosedPrequery() {
        stubQuery(paid("TRADE_SUCCESS", "2026-10-23 18:11:12", "CNY"));
        assertEquals(
                ChannelPaymentOutcome.Kind.SUCCEEDED,
                adapter.close(direct, target, BEFORE_CLOSE).kind());
        verify(client, times(1)).call(eq(direct.binding()), eq(AlipayMethod.QUERY), anyString(), eq(Map.of()));
        verify(client, never()).call(eq(direct.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of()));

        clearInvocations(client);
        stubQuery(query("TRADE_CLOSED"));
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                adapter.close(direct, target, BEFORE_CLOSE).kind());
        verify(client, never()).call(eq(direct.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of()));

        clearInvocations(client);
        stubQuery("{\"code\":\"40004\"}");
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                adapter.close(direct, target, BEFORE_CLOSE).kind());
        verify(client, never()).call(eq(direct.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of()));
    }

    @Test
    void expiredCodePaymentMissingTradeRequiresReview() {
        stubQuery("{\"code\":\"40004\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\"}");
        var expired = new ChannelPaymentTarget(identity, AMOUNT, OffsetDateTime.now(CLOCK), PaymentMethod.PAYMENT_CODE);
        var result = adapter.close(direct, expired, BEFORE_CLOSE);
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, result.kind());
        assertEquals(
                PaymentCloseReview.ALIPAY_EXPIRED_NOT_FOUND,
                PaymentCloseReview.from(result).orElseThrow());
    }

    @Test
    void expiredJsapiMissingTradeRequiresReviewOnlyOnClose() {
        var jsapi = context(
                "revision-1",
                HASH,
                AccessMode.DIRECT,
                new AlipayAccountIdentity("app", "seller", null, null, null),
                Set.of(PaymentMethod.JSAPI));
        stubQuery("{\"code\":\"40004\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\"}", jsapi);
        var expired = new ChannelPaymentTarget(identity, AMOUNT, OffsetDateTime.now(CLOCK), PaymentMethod.JSAPI);
        assertEquals(Optional.empty(), PaymentCloseReview.from(adapter.query(jsapi, expired)));
        var result = adapter.close(jsapi, expired, BEFORE_CLOSE);
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, result.kind());
        assertEquals(
                PaymentCloseReview.ALIPAY_EXPIRED_NOT_FOUND,
                PaymentCloseReview.from(result).orElseThrow());
    }

    @Test
    void expiredProductionH5MissingTradeIsEscalatedWithoutAReleaseOrSandboxProbe() {
        var mixed = context(
                "revision-1",
                HASH,
                AccessMode.DIRECT,
                new AlipayAccountIdentity("app", "seller", null, null, null),
                Set.of(PaymentMethod.H5, PaymentMethod.JSAPI));
        var deadline = OffsetDateTime.now(CLOCK);
        stubQuery("{\"code\":\"40004\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\"}", mixed);
        var pending = adapter.close(
                mixed,
                new ChannelPaymentTarget(identity, AMOUNT, deadline.plusSeconds(1), PaymentMethod.H5),
                BEFORE_CLOSE);
        assertEquals(Optional.empty(), PaymentCloseReview.from(pending));
        var expired = new ChannelPaymentTarget(identity, AMOUNT, deadline, PaymentMethod.H5);
        var result = adapter.close(mixed, expired, BEFORE_CLOSE);
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, result.kind());
        assertEquals(
                PaymentCloseReview.ALIPAY_EXPIRED_H5_NOT_FOUND,
                PaymentCloseReview.from(result).orElseThrow());
        assertEquals(Optional.empty(), PaymentCloseReview.from(adapter.query(mixed, expired)));
        verify(client, never()).exchangeVerified(any(), any(), anyString(), any());
        verify(client, never()).call(any(), eq(AlipayMethod.CLOSE), anyString(), any());
    }

    @Test
    void checkpointFailurePreventsTheRemoteClose() {
        stubQuery(query("WAIT_BUYER_PAY"));
        assertThrows(
                IllegalStateException.class,
                () -> adapter.close(direct, target, before -> {
                    assertEquals(TRADE_NO, before.channelTransactionNo());
                    assertEquals(ChannelPaymentOutcome.Kind.ACCEPTED, before.kind());
                    throw new IllegalStateException("rollback");
                }));
        verify(client, never()).call(any(), eq(AlipayMethod.CLOSE), anyString(), any());
    }

    @Test
    void lostCloseReplyAndLaterClosedTradeCannotProveNoCollectionEvenWithAnUnpaidCheckpoint() {
        when(client.call(eq(direct.binding()), eq(AlipayMethod.QUERY), anyString(), eq(Map.of())))
                .thenReturn(
                        verified(AlipayMethod.QUERY, query("WAIT_BUYER_PAY")),
                        verified(AlipayMethod.QUERY, query("TRADE_CLOSED")),
                        verified(AlipayMethod.QUERY, paid("TRADE_CLOSED", "2026-10-23 18:11:12", "CNY")));
        var saved = new ArrayList<PaymentObservation>();
        when(client.call(eq(direct.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of())))
                .thenAnswer(call -> {
                    assertEquals(1, saved.size());
                    throw new IllegalStateException("lost response");
                });
        assertThrows(IllegalStateException.class, () -> adapter.close(direct, target, saved::add));
        var restarted = new AlipayPaymentAdapter(client, json, CLOCK, false);
        var closed = restarted.close(direct, target, saved::add);
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, closed.kind());
        assertEquals(
                PaymentCloseReview.ALIPAY_CLOSED_UNCONFIRMED,
                PaymentCloseReview.from(closed).orElseThrow());
        var refunded = restarted.close(direct, target, saved::add);
        assertEquals(
                PaymentCloseReview.ALIPAY_CLOSED_WITH_PAYMENT_DATE,
                PaymentCloseReview.from(refunded).orElseThrow());
        assertEquals(1, saved.size());
        verify(client, times(1)).call(any(), eq(AlipayMethod.CLOSE), anyString(), any());
    }

    @Test
    void expiredSandboxH5RequiresTwoMatchingQueriesAndVerifiedClose() {
        var account = new AlipayAccountIdentity("app", "seller", null, null, null);
        var h5 = context("revision-1", HASH, AccessMode.DIRECT, account, Set.of(PaymentMethod.H5));
        var sandbox = new AlipayPaymentAdapter(client, json, CLOCK, true);
        var expired = new ChannelPaymentTarget(
                identity, AMOUNT, OffsetDateTime.now(CLOCK).minusSeconds(60), PaymentMethod.H5);
        var recent = new ChannelPaymentTarget(
                identity, AMOUNT, OffsetDateTime.now(CLOCK).minusSeconds(59), PaymentMethod.H5);
        String absent = "{\"code\":\"40004\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\"}";
        String matching = absent.substring(0, absent.length() - 1) + ",\"out_trade_no\":\"" + ORDER_NO + "\"}";
        stubQuery(matching, h5);
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                adapter.close(h5, expired, BEFORE_CLOSE).kind());
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                sandbox.close(h5, recent, BEFORE_CLOSE).kind());
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                sandbox.close(h5, target, BEFORE_CLOSE).kind());
        stubQuery(absent, h5);
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                sandbox.close(h5, expired, BEFORE_CLOSE).kind());
        verify(client, never()).exchangeVerified(any(), any(), anyString(), any());

        var missing = verified(AlipayMethod.QUERY, matching);
        var success = verified(AlipayMethod.QUERY, paid("TRADE_SUCCESS", "2026-10-23 18:11:12", null));
        when(client.call(eq(h5.binding()), eq(AlipayMethod.QUERY), anyString(), eq(Map.of())))
                .thenReturn(missing, success, missing, missing, missing, missing);
        var failed = verified(AlipayMethod.CLOSE, "{\"code\":\"20000\"}");
        var absentClose = verified(AlipayMethod.CLOSE, absent);
        var close = new AlipayVerifiedExchange(absentClose, HASH, new byte[] {1});
        when(client.exchangeVerified(eq(h5.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of())))
                .thenReturn(close, new AlipayVerifiedExchange(failed, HASH, new byte[] {2}), close);
        assertEquals(
                ChannelPaymentOutcome.Kind.SUCCEEDED,
                sandbox.close(h5, expired, BEFORE_CLOSE).kind());
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                sandbox.close(h5, expired, BEFORE_CLOSE).kind());
        var result = sandbox.close(h5, expired, BEFORE_CLOSE);
        assertEquals(ChannelPaymentOutcome.Kind.NO_COLLECTION, result.kind());
        assertEquals(PaymentObservation.Source.CLOSE_RESPONSE, result.source());
        assertNull(result.channelTransactionNo());
    }

    @Test
    void matchingUnpaidQueryAndCloseProduceNoCollectionWithCompositeEvidence() throws Exception {
        var unpaid = query("WAIT_BUYER_PAY");
        var closePayload =
                "{\"code\":\"10000\",\"out_trade_no\":\"" + ORDER_NO + "\",\"trade_no\":\"" + TRADE_NO + "\"}";
        stubQuery(unpaid);
        when(client.call(eq(direct.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of())))
                .thenReturn(verified(AlipayMethod.CLOSE, closePayload));

        var result = adapter.close(direct, target, BEFORE_CLOSE);

        assertEquals(ChannelPaymentOutcome.Kind.NO_COLLECTION, result.kind());
        assertEquals(PaymentObservation.Source.CLOSE_RESPONSE, result.source());
        assertEquals(identity, result.identity());
        assertEquals(AMOUNT, result.amount());
        assertEquals(TRADE_NO, result.channelTransactionNo());
        var digest = DigestUtils.sha256(
                "alipay-close|" + DigestUtils.sha256(unpaid) + "|" + DigestUtils.sha256(closePayload));
        assertEquals(digest, result.sourceDigest());
        assertEquals("trade-close:" + digest, result.receiptKey());
        var request = json.readValue(capturedRequest(AlipayMethod.CLOSE), Map.class);
        assertEquals(Map.of("out_trade_no", ORDER_NO, "trade_no", TRADE_NO), request);
    }

    @Test
    void closeErrorRequeriesTheSameOrderWhenPaymentWinsRace() {
        var unpaid = query("WAIT_BUYER_PAY");
        var paid = paid("TRADE_SUCCESS", "2026-10-23 18:11:12", "CNY");
        when(client.call(eq(direct.binding()), eq(AlipayMethod.QUERY), anyString(), eq(Map.of())))
                .thenReturn(verified(AlipayMethod.QUERY, unpaid), verified(AlipayMethod.QUERY, paid));
        when(client.call(eq(direct.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of())))
                .thenReturn(verified(AlipayMethod.CLOSE, "{\"code\":\"40004\"}"));

        var result = adapter.close(direct, target, BEFORE_CLOSE);

        assertEquals(ChannelPaymentOutcome.Kind.SUCCEEDED, result.kind());
        assertEquals(TRADE_NO, result.channelTransactionNo());
        assertEquals(
                3,
                mockingDetails(client).getInvocations().stream()
                        .filter(invocation -> invocation.getMethod().getName().equals("call"))
                        .count());
    }

    @Test
    void mixedH5RequeryAfterCloseRaceStillUsesTheFrozenMethod() {
        var mixed = context(
                "revision-1",
                HASH,
                AccessMode.DIRECT,
                new AlipayAccountIdentity("app", "seller", null, null, null),
                Set.of(PaymentMethod.H5, PaymentMethod.JSAPI));
        var expired = new ChannelPaymentTarget(
                identity, AMOUNT, OffsetDateTime.now(CLOCK).minusSeconds(1), PaymentMethod.H5);
        when(client.call(eq(mixed.binding()), eq(AlipayMethod.QUERY), anyString(), eq(Map.of())))
                .thenReturn(
                        verified(AlipayMethod.QUERY, query("WAIT_BUYER_PAY")),
                        verified(AlipayMethod.QUERY, paid("TRADE_SUCCESS", "2026-10-23 18:11:12", null)));
        when(client.call(eq(mixed.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of())))
                .thenReturn(verified(AlipayMethod.CLOSE, "{\"code\":\"40004\"}"));

        var result = adapter.close(mixed, expired, BEFORE_CLOSE);
        assertEquals(ChannelPaymentOutcome.Kind.SUCCEEDED, result.kind());
        assertEquals(TRADE_NO, result.channelTransactionNo());
        verify(client, times(2)).call(eq(mixed.binding()), eq(AlipayMethod.QUERY), anyString(), eq(Map.of()));
    }

    @Test
    void successfulCloseRejectsMismatchedOriginalTradeIdentity() {
        stubQuery(query("WAIT_BUYER_PAY"));
        when(client.call(eq(direct.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of())))
                .thenReturn(verified(
                        AlipayMethod.CLOSE,
                        "{\"code\":\"10000\",\"out_trade_no\":\"other-order\","
                                + "\"trade_no\":\""
                                + TRADE_NO
                                + "\"}"));
        assertThrows(CommonException.class, () -> adapter.close(direct, target, BEFORE_CLOSE));
    }

    @Test
    void rejectsMalformedOrMismatchedCloseResponseAndInvalidBindingBeforeClientIo() {
        stubQuery(query("WAIT_BUYER_PAY"));
        when(client.call(eq(direct.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of())))
                .thenReturn(verified(
                        AlipayMethod.CLOSE,
                        "{\"code\":\"10000\",\"out_trade_no\":\"other\",\"trade_no\":\"" + TRADE_NO + "\"}"));
        assertThrows(CommonException.class, () -> adapter.close(direct, target, BEFORE_CLOSE));

        clearInvocations(client);
        stubQuery(query("WAIT_BUYER_PAY"));
        when(client.call(eq(direct.binding()), eq(AlipayMethod.CLOSE), anyString(), eq(Map.of())))
                .thenReturn(verified(
                        AlipayMethod.CLOSE,
                        "{\"code\":\"10000\",\"out_trade_no\":\"" + ORDER_NO + "\",\"trade_no\":23}"));
        assertThrows(CommonException.class, () -> adapter.close(direct, target, BEFORE_CLOSE));

        clearInvocations(client);
        var wrongRevision = context(
                "wrong-revision",
                HASH,
                AccessMode.DIRECT,
                new AlipayAccountIdentity("app", "seller", null, null, null));
        assertThrows(CommonException.class, () -> adapter.query(wrongRevision, target));
        var wrongHash = context(
                "revision-1",
                "b".repeat(64),
                AccessMode.DIRECT,
                new AlipayAccountIdentity("app", "seller", null, null, null));
        assertThrows(CommonException.class, () -> adapter.close(wrongHash, target, BEFORE_CLOSE));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(CommonException.class, () -> adapter.query(direct, target));
            assertThrows(CommonException.class, () -> adapter.close(direct, target, BEFORE_CLOSE));
        } finally {
            TransactionSynchronizationManager.clear();
        }
        verifyNoInteractions(client);
    }

    @Test
    void acceptsFrozenDirectAndProviderBindings() {
        var providerContext = context(
                "provider-revision",
                HASH,
                AccessMode.SERVICE_PROVIDER,
                new AlipayAccountIdentity("app", "seller", "operator-app", "authorization-ref", "3"));
        var providerTarget = new ChannelPaymentTarget(identity("provider-revision", HASH), AMOUNT);
        stubQuery("{\"code\":\"40004\"}", providerContext);
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                adapter.query(providerContext, providerTarget).kind());
    }

    @Test
    void recoveryRestoresJsapiActionFromTheOriginalWaitingQueryWithoutResubmitting() throws Exception {
        var payableUntil = OffsetDateTime.parse("2026-10-23T19:00:00.987+08:00");
        var recovery = recovery(PaymentMethod.JSAPI, payableUntil);
        stubQuery(query("WAIT_BUYER_PAY"));

        var first = adapter.recover(direct, recovery);
        var repeated = adapter.recover(direct, recovery);

        assertEquals(identity, first.identity());
        assertEquals(AMOUNT, first.amount());
        assertEquals(
                PaymentObservation.Source.QUERY_RESPONSE, first.observation().source());
        assertEquals(ChannelPaymentOutcome.Kind.ACCEPTED, first.observation().kind());
        assertEquals(TRADE_NO, first.observation().channelTransactionNo());
        assertEquals(new AlipayJsapiChannelAction(TRADE_NO, payableUntil.withNano(0)), first.action());
        assertEquals(first, repeated);
        var request = json.readValue(capturedRequest(AlipayMethod.QUERY), Map.class);
        assertEquals(Map.of("out_trade_no", ORDER_NO), request);
        verify(client, times(2)).call(eq(direct.binding()), eq(AlipayMethod.QUERY), anyString(), eq(Map.of()));
        verify(client, never()).call(eq(direct.binding()), eq(AlipayMethod.CREATE), anyString(), eq(Map.of()));
        verify(client, never()).call(eq(direct.binding()), eq(AlipayMethod.PAY), anyString(), eq(Map.of()));
    }

    @Test
    void recoveryOnlyRestoresAnUnexpiredJsapiWaitingAction() {
        var deadline = OffsetDateTime.parse("2026-10-23T19:00:00+08:00");
        assertNoRecoveryAction(recovery(PaymentMethod.PAYMENT_CODE, deadline), query("WAIT_BUYER_PAY"));
        assertNoRecoveryAction(
                recovery(PaymentMethod.JSAPI, OffsetDateTime.parse("2026-10-23T09:00:00Z")), query("WAIT_BUYER_PAY"));
        assertNoRecoveryAction(
                recovery(PaymentMethod.JSAPI, deadline), paid("TRADE_SUCCESS", "2026-10-23 18:11:12", "CNY"));
        assertNoRecoveryAction(
                recovery(PaymentMethod.JSAPI, deadline), "{\"code\":\"40004\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\"}");
        assertNoRecoveryAction(recovery(PaymentMethod.JSAPI, deadline), query("TRADE_CLOSED"));
    }

    @Test
    void recoveryRejectsMismatchedFrozenIdentityBeforeProtocolIo() {
        var invalidIdentity = new ChannelPaymentIdentity(
                "payment-1", "attempt-1", PaymentBrand.ALIPAY, "wrong-revision", HASH, ORDER_NO);
        var invalid = new ChannelPaymentRecovery(
                invalidIdentity, AMOUNT, PaymentMethod.JSAPI, 1, OffsetDateTime.parse("2026-10-23T19:00:00+08:00"));

        assertThrows(CommonException.class, () -> adapter.recover(direct, invalid));
        verifyNoInteractions(client);

        clearInvocations(client);
        var validIdentityWrongAmount = new ChannelPaymentRecovery(
                identity, AMOUNT, PaymentMethod.JSAPI, 1, OffsetDateTime.parse("2026-10-23T19:00:00+08:00"));
        stubQuery(query("WAIT_BUYER_PAY").replace("1250.00", "1249.99"));
        assertThrows(CommonException.class, () -> adapter.recover(direct, validIdentityWrongAmount));
        verify(client).call(eq(direct.binding()), eq(AlipayMethod.QUERY), anyString(), eq(Map.of()));
        verify(client, never()).call(eq(direct.binding()), eq(AlipayMethod.CREATE), anyString(), eq(Map.of()));
        verify(client, never()).call(eq(direct.binding()), eq(AlipayMethod.PAY), anyString(), eq(Map.of()));
    }

    private void assertNoRecoveryAction(ChannelPaymentRecovery recovery, String payload) {
        clearInvocations(client);
        stubQuery(payload);
        var result = adapter.recover(direct, recovery);
        assertEquals(recovery.identity(), result.identity());
        assertEquals(recovery.amount(), result.amount());
        assertEquals(
                PaymentObservation.Source.QUERY_RESPONSE, result.observation().source());
        assertNull(result.action());
        verify(client, times(1)).call(eq(direct.binding()), eq(AlipayMethod.QUERY), anyString(), eq(Map.of()));
        verify(client, never()).call(eq(direct.binding()), eq(AlipayMethod.CREATE), anyString(), eq(Map.of()));
        verify(client, never()).call(eq(direct.binding()), eq(AlipayMethod.PAY), anyString(), eq(Map.of()));
    }

    private ChannelPaymentRecovery recovery(PaymentMethod method, OffsetDateTime payableUntil) {
        return new ChannelPaymentRecovery(identity, AMOUNT, method, 1, payableUntil);
    }

    private void assertQueryRejected(String payload) {
        stubQuery(payload);
        assertThrows(CommonException.class, () -> adapter.query(direct, target));
    }

    private void stubQuery(String payload) {
        stubQuery(payload, direct);
    }

    private void stubQuery(String payload, ChannelExecutionContext context) {
        when(client.call(eq(context.binding()), eq(AlipayMethod.QUERY), anyString(), eq(Map.of())))
                .thenReturn(verified(AlipayMethod.QUERY, payload));
    }

    private String capturedRequest(AlipayMethod method) throws Exception {
        var captor = ArgumentCaptor.forClass(String.class);
        verify(client, atLeastOnce()).call(any(), eq(method), captor.capture(), eq(Map.of()));
        return captor.getValue();
    }
}
