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
package io.github.loadup.payment.app.service;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.domain.model.PaymentReceiptDisposition.APPLIED;
import static io.github.loadup.payment.domain.model.PaymentReceiptDisposition.CONFLICT;
import static io.github.loadup.payment.domain.model.PaymentReceiptDisposition.IGNORED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyBoolean;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentActionDTO;
import io.github.loadup.contracts.payment.PaymentActionType;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.converter.PaymentAcceptanceConverter;
import io.github.loadup.payment.app.converter.PaymentControlConverter;
import io.github.loadup.payment.app.converter.PaymentResultConverter;
import io.github.loadup.payment.app.port.PaymentResultCodec;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentAttemptGateway;
import io.github.loadup.payment.domain.gateway.PaymentControlGateway;
import io.github.loadup.payment.domain.gateway.PaymentResultGateway;
import io.github.loadup.payment.domain.model.ChannelTransactionClaim;
import io.github.loadup.payment.domain.model.GateState;
import io.github.loadup.payment.domain.model.PaymentAttempt;
import io.github.loadup.payment.domain.model.PaymentAttemptState;
import io.github.loadup.payment.domain.model.PaymentChannelReceipt;
import io.github.loadup.payment.domain.model.PaymentResultAnomaly;
import io.github.loadup.payment.domain.model.RiskDecision;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.domain.model.StoredPaymentAttempt;
import io.github.loadup.payment.domain.model.StoredPaymentGate;
import io.github.loadup.payment.execution.model.AlipayAccountIdentity;
import io.github.loadup.payment.execution.model.AlipayH5ChannelAction;
import io.github.loadup.payment.execution.model.AlipayJsapiChannelAction;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.PaymentCloseReview;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.PreparedChannelPayment;
import io.github.loadup.payment.execution.model.WechatCodepaySignal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentResultServiceTest {
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PaymentResultConverter.class.getPackageName());
    final PaymentAcceptanceGateway payments = mock(PaymentAcceptanceGateway.class);
    final PaymentControlGateway changes = mock(PaymentControlGateway.class);
    final PaymentAttemptGateway attempts = mock(PaymentAttemptGateway.class);
    final PaymentResultGateway results = mock(PaymentResultGateway.class);
    final PaymentExecutionLocks locks = mock(PaymentExecutionLocks.class);
    final PaymentResultCodec codec = mock(PaymentResultCodec.class);
    final PaymentEvents events = mock(PaymentEvents.class);
    final PaymentActionService actions = mock(PaymentActionService.class);
    final AtomicReference<StoredPaymentAcceptance> accepted = new AtomicReference<>(AttemptFixtures.accepted(true));
    final AtomicReference<StoredPaymentAttempt> attempt = new AtomicReference<>(AttemptFixtures.prepared()
            .beginSubmission(1, "e".repeat(64), RiskDecision.notConnected(), AttemptFixtures.NOW));
    final AtomicReference<StoredPaymentGate> gate = new AtomicReference<>(AttemptFixtures.gate(false));
    final AtomicReference<ChannelTransactionClaim> claim = new AtomicReference<>();
    final Map<String, PaymentChannelReceipt> receipts = new HashMap<>();
    final List<PaymentResultAnomaly> anomalies = new ArrayList<>();
    final AtomicInteger ids = new AtomicInteger();
    final PaymentAcceptanceServiceTest.UnitTransactions manager = new PaymentAcceptanceServiceTest.UnitTransactions();
    final PaymentResultService service = new PaymentResultService(
            payments,
            changes,
            attempts,
            results,
            locks,
            new PaymentAcceptanceTransactions(manager),
            codec,
            context.getBean(PaymentResultConverter.class),
            context.getBean(PaymentControlConverter.class),
            context.getBean(PaymentAcceptanceConverter.class),
            events,
            () -> "result-" + ids.incrementAndGet(),
            Clock.fixed(AttemptFixtures.NOW.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone()),
            actions);

    PreparedChannelPayment jsapiPayment(Money amount) {
        return channelPayment(amount, PaymentMethod.JSAPI);
    }

    PreparedChannelPayment channelPayment(Money amount, PaymentMethod method) {
        var previous = attempt.get();
        var binding = new ChannelBindingRevision(
                "binding-revision",
                "merchant",
                PaymentBrand.ALIPAY,
                AccessMode.DIRECT,
                "a".repeat(64),
                "credential",
                "v1",
                new AlipayAccountIdentity("app", "seller", null, null, null),
                Set.of(method));
        var channelAttempt = new PaymentAttempt(
                "attempt",
                "payment",
                1,
                accepted.get().payment().amount(),
                binding,
                method,
                "channel-request",
                PaymentAttemptState.SUBMITTING,
                1,
                null);
        var stored = new StoredPaymentAttempt(
                channelAttempt,
                previous.limitOperationId(),
                previous.callerServiceId(),
                previous.requestKey(),
                previous.requestDigest(),
                previous.paymentRequestDigest(),
                previous.preparedInputRef(),
                previous.riskDecision(),
                previous.executionPermitHash(),
                previous.preparedAt(),
                previous.submissionStartedAt(),
                previous.riskConsultationStarted(),
                previous.rowVersion());
        attempt.set(stored);
        return new PreparedChannelPayment(channelAttempt.identity(), amount, method, 1, stored.preparedInputRef());
    }

    ChannelPaymentSubmission jsapiSubmission(PreparedChannelPayment original, String tradeNo) {
        var observation = new PaymentObservation(
                original.identity(),
                ChannelPaymentOutcome.Kind.ACCEPTED,
                original.amount(),
                tradeNo,
                null,
                PaymentObservation.Source.SUBMIT_RESPONSE,
                "submit-receipt",
                "f".repeat(64));
        var action = new AlipayJsapiChannelAction(tradeNo, OffsetDateTime.parse("2026-10-22T14:00:00Z"));
        return new ChannelPaymentSubmission(original.identity(), original.amount(), observation, action);
    }

    ChannelPaymentRecovery recovery(PreparedChannelPayment original) {
        return new ChannelPaymentRecovery(
                original.identity(),
                original.amount(),
                original.method(),
                original.executionEpoch(),
                AttemptFixtures.command().payableUntil());
    }

    ChannelPaymentSubmission jsapiRecoverySubmission(
            ChannelPaymentRecovery original, String tradeNo, PaymentObservation.Source source) {
        var observation = new PaymentObservation(
                original.identity(),
                ChannelPaymentOutcome.Kind.ACCEPTED,
                original.amount(),
                tradeNo,
                null,
                source,
                "query-receipt",
                "f".repeat(64));
        var action = new AlipayJsapiChannelAction(tradeNo, OffsetDateTime.parse("2026-10-22T14:00:00Z"));
        return new ChannelPaymentSubmission(original.identity(), original.amount(), observation, action);
    }

    PaymentObservation observation(ChannelPaymentOutcome.Kind kind, String key, PaymentObservation.Source source) {
        boolean collected = kind == ChannelPaymentOutcome.Kind.SUCCEEDED
                || kind == ChannelPaymentOutcome.Kind.CLOSED_WITH_FUNDS_RETURNED;
        return new PaymentObservation(
                attempt.get().attempt().identity(),
                kind,
                accepted.get().payment().amount(),
                collected ? "channel-transaction" : null,
                collected ? AttemptFixtures.NOW : null,
                source,
                key,
                "f".repeat(64));
    }

    PaymentObservation success() {
        return observation(ChannelPaymentOutcome.Kind.SUCCEEDED, "notification", PaymentObservation.Source.CALLBACK);
    }

    void active() {
        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
    }

    @BeforeEach
    void setup() {
        when(payments.find("payment")).thenAnswer(c -> Optional.of(accepted.get()));
        when(locks.lock("payment", "acquire")).thenAnswer(c -> {
            active();
            return PaymentExecutionBindings.locked(accepted.get(), AttemptFixtures.gate(true), gate.get());
        });
        when(attempts.lock("attempt")).thenAnswer(c -> {
            active();
            return Optional.of(attempt.get());
        });
        when(codec.encode(any())).thenReturn("{\"normalized\":true}");
        when(codec.factsDigest(any())).thenAnswer(c -> {
            PaymentObservation o = c.getArgument(0);
            return "%064x"
                    .formatted(Integer.toUnsignedLong(Objects.hash(
                            o.identity(), o.kind(), o.amount(), o.channelTransactionNo(), o.succeededAt())));
        });
        when(results.receipt(eq("attempt"), any(), anyString()))
                .thenAnswer(c -> Optional.ofNullable(receipts.get(c.getArgument(1) + "/" + c.getArgument(2))));
        when(results.transaction(any(), anyString(), anyString()))
                .thenAnswer(c -> Optional.ofNullable(claim.get())
                        .filter(v -> v.channelTransactionNo().equals(c.getArgument(2))));
        when(results.attemptClaim("attempt"))
                .thenAnswer(c -> Optional.ofNullable(claim.get())
                        .filter(v -> v.identity().attemptId().equals("attempt")));
        doAnswer(c -> {
                    active();
                    attempt.set(c.getArgument(0));
                    return null;
                })
                .when(attempts)
                .update(any(), anyLong());
        doAnswer(c -> {
                    active();
                    accepted.set(c.getArgument(0));
                    return null;
                })
                .when(changes)
                .updatePayment(any(), anyLong());
        doAnswer(c -> {
                    active();
                    accepted.set(c.getArgument(0));
                    return null;
                })
                .when(results)
                .completeSuccess(any(), anyLong(), any());
        doAnswer(c -> {
                    active();
                    gate.set(c.getArgument(0));
                    return null;
                })
                .when(changes)
                .updateGate(any(), anyLong());
        doAnswer(c -> {
                    active();
                    claim.set(c.getArgument(0));
                    return null;
                })
                .when(results)
                .insertClaim(any());
        doAnswer(c -> {
                    active();
                    PaymentChannelReceipt r = c.getArgument(0);
                    receipts.put(r.source() + "/" + r.receiptKey(), r);
                    return null;
                })
                .when(results)
                .insertReceipt(any());
        doAnswer(c -> {
                    active();
                    anomalies.add(c.getArgument(0));
                    return null;
                })
                .when(results)
                .recordAnomaly(any());
        doAnswer(c -> {
                    active();
                    return null;
                })
                .when(events)
                .publish(any(), anyBoolean(), any());
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Test
    void successCommitsClaimAttemptPaymentReceiptAndTargetEventsTogether() {
        var result = service.record(success());
        assertEquals(APPLIED, result.disposition());
        assertEquals(PaymentState.SUCCEEDED, accepted.get().payment().state());
        assertEquals(PaymentAttemptState.SUCCEEDED, attempt.get().attempt().state());
        assertEquals(result.receiptId(), accepted.get().terminalEvidenceId());
        assertEquals(result.receiptId(), claim.get().receiptId());
        assertEquals(1, manager.commits);
        verify(events).publish(eq(accepted.get()), eq(false), any());
    }

    @Test
    void localWapPreparationCommitsActionWithoutAnyFinancialReceiptOrStateMutation() {
        var original = channelPayment(accepted.get().payment().amount(), PaymentMethod.H5);
        var url = "https://openapi.alipay.com/gateway.do?app_id=app&method=alipay.trade.wap.pay"
                + "&format=json&charset=utf-8&sign_type=RSA2&sign=AQ%3D%3D&timestamp=2026-10-22+20%3A00%3A00"
                + "&version=1.0&biz_content=%7B%22product_code%22%3A%22QUICK_WAP_WAY%22%7D";
        var action = new AlipayH5ChannelAction(url, OffsetDateTime.parse("2026-10-22T14:00:00Z"));
        var submission = new ChannelPaymentSubmission(original.identity(), original.amount(), null, action);
        var locked = PaymentExecutionBindings.locked(accepted.get(), AttemptFixtures.gate(true), gate.get());
        doReturn(locked).when(locks).lock("payment", "acquire");
        doAnswer(call -> {
                    active();
                    return null;
                })
                .when(actions)
                .record(locked, original, submission, null);
        var before = accepted.get();

        var result = service.recordSubmission(original, submission);

        assertEquals(IGNORED, result.disposition());
        assertNull(result.receiptId());
        assertSame(before, accepted.get());
        assertEquals(1, manager.commits);
        verify(actions).record(locked, original, submission, null);
        verify(actions).present(locked);
        verifyNoInteractions(results, changes, attempts, events, codec);
        assertThrows(CommonException.class, () -> service.recordRecovery(recovery(original), submission));
    }

    @Test
    void acceptedJsapiSubmissionRecordsActionAfterReceiptAndReturnsActionPresentation() {
        var original = jsapiPayment(accepted.get().payment().amount());
        var submission = jsapiSubmission(original, "trade-1");
        var locked = PaymentExecutionBindings.locked(accepted.get(), AttemptFixtures.gate(true), gate.get());
        var presented = new PaymentExecutionDTO(
                "payment",
                "order",
                "allocation",
                4000,
                "CNY",
                PaymentState.PROCESSING,
                "attempt",
                new PaymentActionDTO(
                        PaymentActionType.INVOKE_JSAPI, OffsetDateTime.parse("2026-10-22T14:00:00Z"), null),
                null,
                1,
                BusinessTime.external(AttemptFixtures.NOW));
        doReturn(locked).when(locks).lock("payment", "acquire");
        when(actions.present(locked)).thenReturn(presented);
        doAnswer(call -> {
                    active();
                    return null;
                })
                .when(actions)
                .record(eq(locked), eq(original), eq(submission), anyString());

        var result = service.recordSubmission(original, submission);

        assertEquals(APPLIED, result.disposition());
        assertEquals("result-1", result.receiptId());
        assertSame(presented, result.payment());
        assertEquals(PaymentState.PROCESSING, accepted.get().payment().state());
        var calls = inOrder(results, actions);
        calls.verify(results)
                .insertReceipt(ArgumentMatchers.argThat(receipt -> receipt.id().equals(result.receiptId())
                        && receipt.identity().equals(original.identity())));
        calls.verify(actions).record(locked, original, submission, result.receiptId());
        calls.verify(actions).present(locked);
        verifyNoInteractions(events);
    }

    @Test
    void recoveredJsapiActionUsesTheSameReceiptThenActionAndPresentationTransaction() {
        var prepared = jsapiPayment(accepted.get().payment().amount());
        var original = recovery(prepared);
        var submission = jsapiRecoverySubmission(original, "trade-recovered", PaymentObservation.Source.QUERY_RESPONSE);
        var locked = PaymentExecutionBindings.locked(accepted.get(), AttemptFixtures.gate(true), gate.get());
        var presented = new PaymentExecutionDTO(
                "payment",
                "order",
                "allocation",
                4000,
                "CNY",
                PaymentState.PROCESSING,
                "attempt",
                new PaymentActionDTO(
                        PaymentActionType.INVOKE_JSAPI, OffsetDateTime.parse("2026-10-22T14:00:00Z"), null),
                null,
                1,
                BusinessTime.external(AttemptFixtures.NOW));
        doReturn(locked).when(locks).lock("payment", "acquire");
        when(actions.present(locked)).thenReturn(presented);
        doAnswer(call -> {
                    active();
                    return null;
                })
                .when(actions)
                .record(eq(locked), eq(original), eq(submission), anyString());

        var result = service.recordRecovery(original, submission);

        assertEquals(APPLIED, result.disposition());
        assertSame(presented, result.payment());
        var calls = inOrder(results, actions);
        calls.verify(results)
                .insertReceipt(ArgumentMatchers.argThat(receipt -> receipt.id().equals(result.receiptId())
                        && receipt.identity().equals(original.identity())));
        calls.verify(actions).record(locked, original, submission, result.receiptId());
        calls.verify(actions).present(locked);
    }

    @Test
    void conflictingRecoveredObservationDoesNotRecordItsAction() {
        var prepared = jsapiPayment(PaymentAmounts.cnyAmount(3999, "CNY"));
        var original = recovery(prepared);
        var submission = jsapiRecoverySubmission(original, "trade-recovered", PaymentObservation.Source.QUERY_RESPONSE);

        var result = service.recordRecovery(original, submission);

        assertEquals(CONFLICT, result.disposition());
        verify(actions, never()).record(any(), any(), any(), anyString());
        verify(actions, never()).present(any());
    }

    @Test
    void recoveryCannotApplyASubmissionResponse() {
        var prepared = jsapiPayment(accepted.get().payment().amount());
        var original = recovery(prepared);
        var submission =
                jsapiRecoverySubmission(original, "trade-recovered", PaymentObservation.Source.SUBMIT_RESPONSE);

        assertThrows(CommonException.class, () -> service.recordRecovery(original, submission));

        verifyNoInteractions(locks, results, actions);
    }

    @Test
    void actionRecordingFailurePropagatesAndRollsBackTheUnitTransaction() {
        var original = jsapiPayment(accepted.get().payment().amount());
        var submission = jsapiSubmission(original, "trade-1");
        var locked = PaymentExecutionBindings.locked(accepted.get(), AttemptFixtures.gate(true), gate.get());
        doReturn(locked).when(locks).lock("payment", "acquire");
        doAnswer(call -> {
                    active();
                    throw new CommonException(DEPENDENCY_UNAVAILABLE);
                })
                .when(actions)
                .record(eq(locked), eq(original), eq(submission), anyString());

        assertThrows(CommonException.class, () -> service.recordSubmission(original, submission));

        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
        // The in-memory receipt map does not roll back; the transaction counters only verify lifecycle
        // propagation.
        verify(results).insertReceipt(any());
    }

    @Test
    void conflictingObservationDoesNotAttemptToRecordItsAction() {
        var original = jsapiPayment(PaymentAmounts.cnyAmount(3999, "CNY"));
        var submission = jsapiSubmission(original, "trade-1");

        var result = service.recordSubmission(original, submission);

        assertEquals(CONFLICT, result.disposition());
        verify(actions, never()).record(any(), any(), any(), anyString());
        verify(actions, never()).present(any());
    }

    @Test
    void identicalReceiptWithAnotherSignatureDigestDoesNotRepeatFinancialEffects() {
        var original = success();
        var result = service.record(original);
        clearInvocations(results, changes, attempts, events);
        var rewrapped = new PaymentObservation(
                original.identity(),
                original.kind(),
                original.amount(),
                original.channelTransactionNo(),
                original.succeededAt(),
                original.source(),
                original.receiptKey(),
                "d".repeat(64));
        assertEquals(result, service.record(rewrapped));
        verifyNoInteractions(events);
        verify(results, never()).insertClaim(any());
        verify(changes, never()).updatePayment(any(), anyLong());
    }

    @Test
    void laterIndependentSuccessReceiptKeepsTheFirstClaimEvidenceAndCapacity() {
        service.record(success());
        var evidence = accepted.get().terminalEvidenceId();
        clearInvocations(events);
        var result = service.record(
                observation(ChannelPaymentOutcome.Kind.SUCCEEDED, "query-1", PaymentObservation.Source.QUERY_RESPONSE));
        assertEquals(IGNORED, result.disposition());
        assertEquals(evidence, accepted.get().terminalEvidenceId());
        verifyNoInteractions(events);
    }

    @Test
    void sameReceiptWithChangedFinancialFactsRetainsAnomalyWithoutRewritingSuccess() {
        var original = success();
        service.record(original);
        var changed = new PaymentObservation(
                original.identity(),
                original.kind(),
                PaymentAmounts.cnyAmount(3999, "CNY"),
                original.channelTransactionNo(),
                original.succeededAt(),
                original.source(),
                original.receiptKey(),
                original.sourceDigest());
        assertEquals(CONFLICT, service.record(changed).disposition());
        assertEquals("RECEIPT_FACTS_CONFLICT", anomalies.getFirst().reasonCode());
        assertEquals(4000, accepted.get().payment().amount().getCent());
        assertEquals(1, receipts.size());
    }

    @Test
    void mismatchedAmountIsEvidenceOnlyAndDoesNotInitializeRefundCapacity() {
        var o = success();
        var wrong = new PaymentObservation(
                o.identity(),
                o.kind(),
                PaymentAmounts.cnyAmount(3999, "CNY"),
                o.channelTransactionNo(),
                o.succeededAt(),
                o.source(),
                o.receiptKey(),
                o.sourceDigest());
        assertEquals(CONFLICT, service.record(wrong).disposition());
        assertNull(claim.get());
        assertEquals("PAYMENT_AMOUNT_MISMATCH", anomalies.getFirst().reasonCode());
        verifyNoInteractions(events);
    }

    @Test
    void wrongObservationTargetIsAuditableBeforeCorruptBindingWhileTheCorrectTargetFailsWithoutFinancialWrites() {
        var o = success();
        var i = o.identity();
        var identity = new ChannelPaymentIdentity(
                i.paymentId(),
                i.attemptId(),
                i.channel(),
                i.bindingRevisionId(),
                i.accountScopeHash(),
                "other-request");
        var wrong = new PaymentObservation(
                identity,
                o.kind(),
                o.amount(),
                o.channelTransactionNo(),
                o.succeededAt(),
                o.source(),
                o.receiptKey(),
                o.sourceDigest());
        var previous = attempt.get();
        attempt.set(new StoredPaymentAttempt(
                previous.attempt(),
                previous.limitOperationId(),
                "corrupt-caller",
                previous.requestKey(),
                previous.requestDigest(),
                previous.paymentRequestDigest(),
                previous.preparedInputRef(),
                previous.riskDecision(),
                previous.executionPermitHash(),
                previous.preparedAt(),
                previous.submissionStartedAt(),
                previous.riskConsultationStarted(),
                previous.rowVersion()));
        assertEquals(CONFLICT, service.record(wrong).disposition());
        assertEquals("PAYMENT_IDENTITY_MISMATCH", anomalies.getFirst().reasonCode());
        assertNull(claim.get());
        assertEquals(1, receipts.size());
        var correctTarget = new PaymentObservation(
                o.identity(),
                o.kind(),
                o.amount(),
                o.channelTransactionNo(),
                o.succeededAt(),
                o.source(),
                "correct-target-corrupt-binding",
                o.sourceDigest());
        var rejected = assertThrows(CommonException.class, () -> service.record(correctTarget));
        assertEquals(PaymentResultCodeEnum.SNAPSHOT_INVALID, rejected.getResultCode());
        assertEquals(1, receipts.size());
        assertEquals(1, anomalies.size());
        verify(attempts, never()).update(any(), anyLong());
        verify(changes, never()).updatePayment(any(), anyLong());
        verify(results, never()).insertClaim(any());
        verifyNoInteractions(events);
    }

    @Test
    void observationBeforeY2CannotInventAnExternalSubmission() {
        attempt.set(AttemptFixtures.prepared());
        assertEquals(CONFLICT, service.record(success()).disposition());
        assertEquals("OBSERVATION_BEFORE_SUBMISSION", anomalies.getFirst().reasonCode());
        assertNull(claim.get());
    }

    @Test
    void unknownRemainsInFlightAndAcceptedCannotUndoThatUncertainty() {
        service.record(
                observation(ChannelPaymentOutcome.Kind.UNKNOWN, "query-1", PaymentObservation.Source.QUERY_RESPONSE));
        assertEquals(PaymentState.UNKNOWN, accepted.get().payment().state());
        var result = service.record(
                observation(ChannelPaymentOutcome.Kind.ACCEPTED, "query-2", PaymentObservation.Source.QUERY_RESPONSE));
        assertEquals(IGNORED, result.disposition());
        assertEquals(PaymentAttemptState.UNKNOWN, attempt.get().attempt().state());
        verify(events, Mockito.times(1)).publishSnapshot(eq(accepted.get()), any());
        verify(events, never()).publish(any(), anyBoolean(), any());
    }

    @Test
    void verifiedCodepayNoticeBlocksReversalButAllowsCanonicalSuccess() {
        var code = AttemptFixtures.prepared(PaymentMethod.PAYMENT_CODE)
                .beginSubmission(1, "e".repeat(64), RiskDecision.notConnected(), AttemptFixtures.NOW);
        attempt.set(code);
        var hint = WechatCodepaySignal.paidSignal(
                code.attempt().identity(),
                code.attempt().amount(),
                "channel-transaction",
                PaymentObservation.Source.CALLBACK,
                "e".repeat(64));
        service.record(hint);
        verifyNoInteractions(events);
        accepted.set(context.getBean(PaymentControlConverter.class)
                .withPayment(accepted.get(), accepted.get().payment().requestClose(), null));
        gate.set(context.getBean(PaymentControlConverter.class)
                .withGate(gate.get(), gate.get().gate().fence(1)));
        var intent = WechatCodepaySignal.WECHAT_REVERSE_INTENT.mark(
                observation(ChannelPaymentOutcome.Kind.UNKNOWN, "pre", PaymentObservation.Source.QUERY_RESPONSE));
        assertThrows(
                CommonException.class,
                () -> service.checkpointReversal(code, intent, WechatCodepaySignal.WECHAT_REVERSE_INTENT));
        assertEquals(APPLIED, service.record(success()).disposition());
    }

    @Test
    void codepaySubmitSignalRejectsDifferentCanonicalTrade() {
        var code = AttemptFixtures.prepared(PaymentMethod.PAYMENT_CODE)
                .beginSubmission(1, "e".repeat(64), RiskDecision.notConnected(), AttemptFixtures.NOW);
        attempt.set(code);
        service.record(WechatCodepaySignal.paidSignal(
                code.attempt().identity(),
                code.attempt().amount(),
                "other-trade",
                PaymentObservation.Source.SUBMIT_RESPONSE,
                "e".repeat(64)));
        assertEquals(CONFLICT, service.record(success()).disposition());
        assertEquals("WECHAT_CODEPAY_TRANSACTION_CONFLICT", anomalies.getFirst().reasonCode());
        verifyNoInteractions(events);
    }

    @Test
    void codepayReversalNeedsBothCheckpointsForOneRelease() {
        var code = AttemptFixtures.prepared(PaymentMethod.PAYMENT_CODE)
                .beginSubmission(1, "e".repeat(64), RiskDecision.notConnected(), AttemptFixtures.NOW);
        attempt.set(code);
        accepted.set(context.getBean(PaymentControlConverter.class)
                .withPayment(accepted.get(), accepted.get().payment().requestClose(), null));
        gate.set(context.getBean(PaymentControlConverter.class)
                .withGate(gate.get(), gate.get().gate().fence(1)));
        var intent = WechatCodepaySignal.WECHAT_REVERSE_INTENT.mark(
                observation(ChannelPaymentOutcome.Kind.UNKNOWN, "pre", PaymentObservation.Source.QUERY_RESPONSE));
        var ack = WechatCodepaySignal.WECHAT_REVERSE_ACK.mark(
                observation(ChannelPaymentOutcome.Kind.UNKNOWN, "ack", PaymentObservation.Source.CLOSE_RESPONSE));
        assertThrows(
                CommonException.class,
                () -> service.checkpointReversal(code, ack, WechatCodepaySignal.WECHAT_REVERSE_ACK));
        service.checkpointReversal(code, intent, WechatCodepaySignal.WECHAT_REVERSE_INTENT);
        assertThrows(
                CommonException.class,
                () -> service.checkpointReversal(code, intent, WechatCodepaySignal.WECHAT_REVERSE_INTENT));
        service.checkpointReversal(code, ack, WechatCodepaySignal.WECHAT_REVERSE_ACK);
        assertEquals(PaymentState.CLOSING, accepted.get().payment().state());
        verifyNoInteractions(events);
        var proof = observation(
                ChannelPaymentOutcome.Kind.NO_COLLECTION,
                "wechat-reverse:" + "f".repeat(64),
                PaymentObservation.Source.CLOSE_RESPONSE);
        var applied = service.record(proof);
        assertEquals(APPLIED, applied.disposition());
        assertEquals(applied.receiptId(), service.record(proof).receiptId());
        assertEquals(PaymentState.CLOSED, accepted.get().payment().state());
        verify(events).publish(any(), eq(true), any());
    }

    @Test
    void codepayReversalFencesLateSuccessAndPreventsAutomaticReleaseAfterAConflict() {
        var code = AttemptFixtures.prepared(PaymentMethod.PAYMENT_CODE)
                .beginSubmission(1, "e".repeat(64), RiskDecision.notConnected(), AttemptFixtures.NOW);
        attempt.set(code);
        var intent = WechatCodepaySignal.WECHAT_REVERSE_INTENT.mark(
                observation(ChannelPaymentOutcome.Kind.UNKNOWN, "pre", PaymentObservation.Source.QUERY_RESPONSE));
        assertThrows(
                CommonException.class,
                () -> service.checkpointReversal(code, intent, WechatCodepaySignal.WECHAT_REVERSE_INTENT));
        accepted.set(context.getBean(PaymentControlConverter.class)
                .withPayment(accepted.get(), accepted.get().payment().requestClose(), null));
        gate.set(context.getBean(PaymentControlConverter.class)
                .withGate(gate.get(), gate.get().gate().fence(1)));
        service.checkpointReversal(code, intent, WechatCodepaySignal.WECHAT_REVERSE_INTENT);
        assertEquals(CONFLICT, service.record(success()).disposition());
        assertEquals("WECHAT_SUCCESS_DURING_REVERSAL", anomalies.getFirst().reasonCode());
        var ack = WechatCodepaySignal.WECHAT_REVERSE_ACK.mark(
                observation(ChannelPaymentOutcome.Kind.UNKNOWN, "ack", PaymentObservation.Source.CLOSE_RESPONSE));
        service.checkpointReversal(code, ack, WechatCodepaySignal.WECHAT_REVERSE_ACK);
        assertEquals(ack.sourceDigest(), service.reversalAck(code));
        var closed = observation(
                ChannelPaymentOutcome.Kind.NO_COLLECTION,
                "wechat-reverse:" + "f".repeat(64),
                PaymentObservation.Source.CLOSE_RESPONSE);
        assertEquals(CONFLICT, service.record(closed).disposition());
        assertEquals(PaymentState.CLOSING, accepted.get().payment().state());
        verifyNoInteractions(events);
    }

    @Test
    void codepayFundsReturnedRequiresCompensationAndCannotCreateRefundCapacity() {
        attempt.set(AttemptFixtures.prepared(PaymentMethod.PAYMENT_CODE)
                .beginSubmission(1, "e".repeat(64), RiskDecision.notConnected(), AttemptFixtures.NOW));
        var returned = observation(
                ChannelPaymentOutcome.Kind.CLOSED_WITH_FUNDS_RETURNED,
                "returned",
                PaymentObservation.Source.QUERY_RESPONSE);
        assertEquals(CONFLICT, service.record(returned).disposition());
        assertEquals(CONFLICT, service.record(returned).disposition());
        assertEquals(1, anomalies.size());
        assertEquals(
                "WECHAT_REVOKED_REQUIRES_COMPENSATION", anomalies.getFirst().reasonCode());
        assertEquals(CONFLICT, service.record(success()).disposition());
        assertNull(claim.get());
        verifyNoInteractions(events);
    }

    @Test
    void verifiedCodepayRejectionReleasesOnceAndPreservesTheChannelReceipt() {
        attempt.set(AttemptFixtures.prepared(PaymentMethod.PAYMENT_CODE)
                .beginSubmission(1, "e".repeat(64), RiskDecision.notConnected(), AttemptFixtures.NOW));
        var rejected = observation(
                ChannelPaymentOutcome.Kind.NO_COLLECTION,
                "wechat-v2-micropay:AUTHCODEEXPIRE:" + "f".repeat(64),
                PaymentObservation.Source.SUBMIT_RESPONSE);
        var result = service.record(rejected);
        assertEquals(APPLIED, result.disposition());
        assertEquals(result.receiptId(), service.record(rejected).receiptId());
        assertEquals(PaymentState.FAILED, accepted.get().payment().state());
        assertEquals(result.receiptId(), accepted.get().terminalEvidenceId());
        verify(events).publish(any(), eq(true), any());
    }

    @Test
    void alipayCloseIntentSurvivesReplayAndRejectsAnotherTradeOnTheSameAttempt() {
        var channel = channelPayment(accepted.get().payment().amount(), PaymentMethod.H5);
        accepted.set(context.getBean(PaymentControlConverter.class)
                .withPayment(accepted.get(), accepted.get().payment().requestClose(), null));
        gate.set(context.getBean(PaymentControlConverter.class)
                .withGate(gate.get(), gate.get().gate().fence(1)));
        var deadline = AttemptFixtures.command().payableUntil();
        var unpaid = new PaymentObservation(
                channel.identity(),
                ChannelPaymentOutcome.Kind.ACCEPTED,
                channel.amount(),
                "trade-1",
                null,
                PaymentObservation.Source.QUERY_RESPONSE,
                "query-1",
                "a".repeat(64));
        service.rememberAlipayClose(attempt.get(), deadline, unpaid);
        service.rememberAlipayClose(attempt.get(), deadline, unpaid);
        assertEquals(1, receipts.size());
        var receipt = receipts.values().iterator().next();
        assertEquals("ALIPAY_CLOSE_INTENT", receipt.reasonCode());
        assertEquals(unpaid.sourceDigest(), receipt.sourceDigest());
        var other = new PaymentObservation(
                channel.identity(),
                ChannelPaymentOutcome.Kind.ACCEPTED,
                channel.amount(),
                "trade-2",
                null,
                PaymentObservation.Source.QUERY_RESPONSE,
                "query-2",
                "b".repeat(64));
        assertThrows(CommonException.class, () -> service.rememberAlipayClose(attempt.get(), deadline, other));
        assertEquals("ALIPAY_CLOSE_TRADE_CONFLICT", anomalies.getFirst().reasonCode());
        assertEquals(PaymentState.CLOSING, accepted.get().payment().state());
        verifyNoInteractions(events);
    }

    @Test
    void ambiguousAlipayCloseIsAuditedOnceAndCannotBlockALaterVerifiedSuccess() {
        channelPayment(accepted.get().payment().amount(), PaymentMethod.H5);
        accepted.set(context.getBean(PaymentControlConverter.class)
                .withPayment(accepted.get(), accepted.get().payment().requestClose(), null));
        gate.set(context.getBean(PaymentControlConverter.class)
                .withGate(gate.get(), gate.get().gate().fence(1)));
        var unknown =
                observation(ChannelPaymentOutcome.Kind.UNKNOWN, "query", PaymentObservation.Source.QUERY_RESPONSE);
        var review = PaymentCloseReview.ALIPAY_EXPIRED_H5_NOT_FOUND.observation(unknown);
        var first = service.record(review);
        assertEquals(CONFLICT, first.disposition());
        assertEquals(first.receiptId(), service.record(review).receiptId());
        assertEquals(1, anomalies.size());
        assertEquals("ALIPAY_EXPIRED_H5_NOT_FOUND", anomalies.getFirst().reasonCode());
        assertEquals(PaymentState.CLOSING, accepted.get().payment().state());
        assertNull(accepted.get().terminalEvidenceId());
        verifyNoInteractions(events);
        service.record(success());
        assertEquals(PaymentState.SUCCEEDED, accepted.get().payment().state());
        verify(events).publish(any(), eq(true), any());
    }

    @Test
    void verifiedCollectionDuringClosingStillRecordsTheFundsForDownstreamCompensation() {
        accepted.set(context.getBean(PaymentControlConverter.class)
                .withPayment(accepted.get(), accepted.get().payment().requestClose(), null));
        gate.set(context.getBean(PaymentControlConverter.class)
                .withGate(gate.get(), gate.get().gate().fence(1)));
        service.record(success());
        assertEquals(PaymentState.SUCCEEDED, accepted.get().payment().state());
        verify(events).publish(any(), eq(true), any());
    }

    @Test
    void definitiveNoCollectionFencesExecutionAndFailsPaymentWithoutRefundCapacity() {
        var result = service.record(observation(
                ChannelPaymentOutcome.Kind.NO_COLLECTION, "query-1", PaymentObservation.Source.QUERY_RESPONSE));
        assertEquals(APPLIED, result.disposition());
        assertEquals(PaymentState.FAILED, accepted.get().payment().state());
        assertEquals(PaymentAttemptState.FAILED, attempt.get().attempt().state());
        assertEquals(GateState.FENCED, gate.get().gate().state());
        assertEquals(result.receiptId(), accepted.get().terminalEvidenceId());
        verify(events).publish(any(), eq(true), any());
    }

    @Test
    void definitiveNoCollectionCompletesAnExistingCloseRequest() {
        accepted.set(context.getBean(PaymentControlConverter.class)
                .withPayment(accepted.get(), accepted.get().payment().requestClose(), null));
        service.record(observation(
                ChannelPaymentOutcome.Kind.NO_COLLECTION, "query-1", PaymentObservation.Source.QUERY_RESPONSE));
        assertEquals(PaymentState.CLOSED, accepted.get().payment().state());
    }

    @Test
    void negativeTerminalObservationCannotEraseACommittedSuccess() {
        service.record(success());
        clearInvocations(events);
        assertEquals(
                CONFLICT,
                service.record(observation(
                                ChannelPaymentOutcome.Kind.NO_COLLECTION,
                                "query-1",
                                PaymentObservation.Source.QUERY_RESPONSE))
                        .disposition());
        assertEquals(PaymentState.SUCCEEDED, accepted.get().payment().state());
        verifyNoInteractions(events);
    }

    @Test
    void secondRealTransactionForTheSameAttemptIsAnomalyAndCannotReplaceTheFirst() {
        var original = success();
        service.record(original);
        var other = new PaymentObservation(
                original.identity(),
                original.kind(),
                original.amount(),
                "second-transaction",
                original.succeededAt(),
                PaymentObservation.Source.QUERY_RESPONSE,
                "query-1",
                original.sourceDigest());
        assertEquals(CONFLICT, service.record(other).disposition());
        assertEquals("ATTEMPT_TRANSACTION_CONFLICT", anomalies.getFirst().reasonCode());
        assertEquals("channel-transaction", claim.get().channelTransactionNo());
    }

    @Test
    void reversalRequiresIndependentCompensationInsteadOfRewritingGrossPaidAmount() {
        assertEquals(
                CONFLICT,
                service.record(observation(
                                ChannelPaymentOutcome.Kind.CLOSED_WITH_FUNDS_RETURNED,
                                "reversal",
                                PaymentObservation.Source.CALLBACK))
                        .disposition());
        assertEquals(
                "FUNDS_RETURNED_REQUIRES_COMPENSATION", anomalies.getFirst().reasonCode());
        assertNull(claim.get());
    }

    @Test
    void intermediateObservationAfterSuccessCannotRegressTheTerminalState() {
        service.record(success());
        clearInvocations(events);
        var result = service.record(
                observation(ChannelPaymentOutcome.Kind.UNKNOWN, "query-1", PaymentObservation.Source.QUERY_RESPONSE));
        assertEquals(IGNORED, result.disposition());
        assertEquals(PaymentState.SUCCEEDED, accepted.get().payment().state());
        verifyNoInteractions(events);
    }

    @Test
    void outboxFailureRollsBackTheY3BoundaryInsteadOfAcknowledgingSuccess() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(events).publish(any(), anyBoolean(), any());
        assertThrows(CommonException.class, () -> service.record(success()));
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
        // Mock maps do not model database rollback; actual persistence is a separate PostgreSQL
        // acceptance gate.
    }

    @Test
    void externalTransactionIsRejectedBeforeAuthorityOrReceiptAccess() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> service.record(success()))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(payments, results, events);
    }
}
