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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.OUTCOME_UNKNOWN;
import static io.github.loadup.payment.domain.model.PaymentReceiptDisposition.APPLIED;
import static io.github.loadup.payment.domain.model.PaymentReceiptDisposition.CONFLICT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.converter.PaymentControlConverter;
import io.github.loadup.payment.app.converter.PaymentSubmissionConverter;
import io.github.loadup.payment.app.model.PaymentResultApplication;
import io.github.loadup.payment.app.model.PaymentSubmissionTicket;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.client.command.PaymentExecuteCommand;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentActionGateway;
import io.github.loadup.payment.domain.gateway.PaymentAttemptGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.gateway.PaymentControlGateway;
import io.github.loadup.payment.domain.model.NoCollectionEvidence;
import io.github.loadup.payment.domain.model.PaymentActionSource;
import io.github.loadup.payment.domain.model.PaymentAttempt;
import io.github.loadup.payment.domain.model.PaymentAttemptState;
import io.github.loadup.payment.domain.model.RiskDecision;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.domain.model.StoredPaymentAction;
import io.github.loadup.payment.domain.model.StoredPaymentAttempt;
import io.github.loadup.payment.execution.error.ChannelResultCodeEnum;
import io.github.loadup.payment.execution.error.ChannelSubmissionRejected;
import io.github.loadup.payment.execution.model.AlipayAccountIdentity;
import io.github.loadup.payment.execution.model.AlipayH5ChannelAction;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.PreparedChannelPayment;
import io.github.loadup.payment.execution.model.UnionpayAccountIdentity;
import io.github.loadup.payment.execution.model.UnionpayH5ChannelAction;
import io.github.loadup.payment.execution.model.WechatCodepaySignal;
import io.github.loadup.payment.execution.model.WechatH5ChannelAction;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentExecutionServiceTest {
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PaymentControlConverter.class.getPackageName());
    final PaymentAcceptanceGateway payments = mock(PaymentAcceptanceGateway.class);
    final PaymentAttemptGateway attempts = mock(PaymentAttemptGateway.class);
    final PaymentActionGateway actions = mock(PaymentActionGateway.class);
    final PaymentControlGateway changes = mock(PaymentControlGateway.class);
    final PaymentExecutionLocks locks = mock(PaymentExecutionLocks.class);
    final PaymentInitialAttemptService initial = mock(PaymentInitialAttemptService.class);
    final PaymentSubmissionPreparation submission = mock(PaymentSubmissionPreparation.class);
    final PaymentChannelGateway channels = mock(PaymentChannelGateway.class);
    final PaymentResultService results = mock(PaymentResultService.class);
    final PaymentCloseService closing = mock(PaymentCloseService.class);
    final PaymentAcceptanceCodec codec = mock(PaymentAcceptanceCodec.class);
    final PaymentEvents events = mock(PaymentEvents.class);
    final PaymentAcceptanceServiceTest.UnitTransactions manager = new PaymentAcceptanceServiceTest.UnitTransactions();
    final PaymentAcceptanceTransactions transactions = new PaymentAcceptanceTransactions(manager);
    final AtomicReference<StoredPaymentAcceptance> accepted = new AtomicReference<>(AttemptFixtures.accepted(true));
    final AtomicReference<StoredPaymentAttempt> stored = new AtomicReference<>(AttemptFixtures.prepared());
    final IdGenerator ids = mock(IdGenerator.class);
    final Clock clock =
            Clock.fixed(AttemptFixtures.NOW.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone());
    final PaymentExecutionService service = serviceAt(0);

    private PaymentExecutionService serviceAt(long elapsedSeconds) {
        return new PaymentExecutionService(
                payments,
                attempts,
                actions,
                changes,
                locks,
                initial,
                submission,
                channels,
                results,
                closing,
                codec,
                context.getBean(PaymentControlConverter.class),
                events,
                transactions,
                ids,
                Clock.offset(clock, Duration.ofSeconds(elapsedSeconds)),
                context.getBean(PaymentSubmissionConverter.class));
    }

    final PaymentSubmissionConverter conversions = context.getBean(PaymentSubmissionConverter.class);
    final PreparedChannelPayment prepared = new PreparedChannelPayment(
            stored.get().attempt().identity(),
            stored.get().attempt().amount(),
            stored.get().attempt().method(),
            1,
            stored.get().preparedInputRef());

    @BeforeEach
    void setup() {
        when(payments.find("payment")).thenAnswer(c -> Optional.of(accepted.get()));
        when(locks.lock("payment", "acquire")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return PaymentExecutionBindings.locked(
                    accepted.get(), AttemptFixtures.gate(true), AttemptFixtures.gate(false));
        });
        when(attempts.lock("attempt")).thenAnswer(c -> Optional.of(stored.get()));
        when(codec.decode(any())).thenReturn(AttemptFixtures.command());
        when(codec.checksum(anyString())).thenReturn("a".repeat(64));
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Test
    void synchronousCodepaySuccessIsRecordedBeforeCanonicalQuery() {
        stored.set(AttemptFixtures.prepared(PaymentMethod.PAYMENT_CODE));
        var attempt = stored.get().attempt();
        var code = new PreparedChannelPayment(
                attempt.identity(),
                attempt.amount(),
                attempt.method(),
                1,
                stored.get().preparedInputRef());
        when(submission.prepare("payment", "attempt"))
                .thenReturn(Optional.of(new PaymentSubmissionTicket("payment", "attempt", code)));
        var signal = WechatCodepaySignal.paidSignal(
                code.identity(), code.amount(), "txn", PaymentObservation.Source.SUBMIT_RESPONSE, "e".repeat(64));
        var response = new ChannelPaymentSubmission(code.identity(), code.amount(), signal, null);
        when(channels.submit(code)).thenReturn(response);
        when(results.recordSubmission(code, response)).thenReturn(result());
        var success = new PaymentObservation(
                code.identity(),
                ChannelPaymentOutcome.Kind.SUCCEEDED,
                code.amount(),
                "txn",
                AttemptFixtures.NOW,
                PaymentObservation.Source.QUERY_RESPONSE,
                "query",
                "d".repeat(64));
        when(channels.query(any())).thenReturn(success);
        when(results.record(success)).thenReturn(result());
        service.progress("payment");
        var order = inOrder(results, channels);
        order.verify(results).recordSubmission(code, response);
        order.verify(channels).query(any());
        order.verify(results).record(success);
    }

    @Test
    void initWinnerSubmitsOnlyReturnedTicketAndRecordsOutsideLocalTransaction() {
        var ticket = new PaymentSubmissionTicket("payment", "attempt", prepared);
        when(submission.prepare("payment", "attempt")).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return Optional.of(ticket);
        });
        when(channels.submit(prepared)).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return submitted();
        });
        when(results.recordSubmission(eq(prepared), any())).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return result();
        });

        service.progress("payment");

        var calls = inOrder(submission, channels, results);
        calls.verify(submission).prepare("payment", "attempt");
        calls.verify(channels).submit(prepared);
        calls.verify(results).recordSubmission(eq(prepared), any());
        verifyNoInteractions(initial);
    }

    @Test
    void acceptedPaymentWithoutAttemptCreatesInitialAttemptUnderLockBeforeTakingTicket() {
        var before = AttemptFixtures.accepted(false);
        accepted.set(before);
        when(initial.create(eq(before), anyString(), anyString())).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            var created = AttemptFixtures.accepted(true);
            accepted.set(created);
            stored.set(AttemptFixtures.prepared());
            return created;
        });
        when(submission.prepare("payment", "attempt")).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return Optional.of(new PaymentSubmissionTicket("payment", "attempt", prepared));
        });
        when(channels.submit(prepared)).thenReturn(submitted());
        when(results.recordSubmission(eq(prepared), any())).thenReturn(result());

        service.progress("payment");

        assertEquals("attempt", accepted.get().payment().activeAttemptId());
        assertEquals(PaymentAttemptState.INIT, stored.get().attempt().state());
        var calls = inOrder(initial, submission, channels, results);
        calls.verify(initial).create(eq(before), anyString(), anyString());
        calls.verify(submission).prepare("payment", "attempt");
        calls.verify(channels).submit(prepared);
        calls.verify(results).recordSubmission(eq(prepared), any());
    }

    @Test
    void startedAttemptsRecoverTheirOriginalFrozenExecutionAndNeverAcquireAnotherTicket() {
        for (var state : new PaymentAttemptState[] {
            PaymentAttemptState.SUBMITTING, PaymentAttemptState.PENDING, PaymentAttemptState.UNKNOWN
        }) {
            clearInvocations(channels, submission, results);
            stored.set(started(state));
            var payableUntil = AttemptFixtures.command().payableUntil();
            var recovery = conversions.toRecovery(stored.get(), payableUntil);
            assertEquals(stored.get().attempt().identity(), recovery.identity());
            assertEquals(stored.get().attempt().amount(), recovery.amount());
            assertEquals(stored.get().attempt().method(), recovery.method());
            assertEquals(stored.get().attempt().executionEpoch(), recovery.executionEpoch());
            assertEquals(payableUntil, recovery.payableUntil());
            when(attempts.lock("attempt")).thenReturn(Optional.of(stored.get()));
            var recovered = recovered(recovery);
            when(channels.recover(recovery)).thenReturn(recovered);
            when(results.recordRecovery(recovery, recovered)).thenReturn(result());
            service.progress("payment");
            verify(channels).recover(recovery);
            verify(results).recordRecovery(recovery, recovered);
            verify(channels, never()).query(any());
            verify(submission, never()).prepare(anyString(), anyString());
            verify(channels, never()).submit(any());
        }
    }

    private StoredPaymentAction wechatAction(long epoch) {
        var attempt = stored.get().attempt();
        return new StoredPaymentAction(
                attempt.identity(),
                attempt.amount(),
                epoch,
                new WechatH5ChannelAction(
                        "https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?token=test",
                        OffsetDateTime.now(clock).plusMinutes(5)),
                PaymentActionSource.CHANNEL_RECEIPT,
                "receipt",
                "b".repeat(64),
                AttemptFixtures.NOW);
    }

    @Test
    void wechatH5QueriesWhileUsableThenFencesAndClosesAtActionExpiry() {
        stored.set(started(PaymentAttemptState.PENDING));
        when(actions.find("attempt")).thenReturn(Optional.of(wechatAction(1)));
        var deadline = AttemptFixtures.command().payableUntil();
        var recovery = conversions.toRecovery(stored.get(), deadline);
        var response = recovered(recovery);
        when(channels.recover(recovery)).thenReturn(response);
        when(results.recordRecovery(recovery, response)).thenReturn(result());
        serviceAt(299).progress("payment");
        verify(channels).recover(recovery);
        verifyNoInteractions(changes, closing);

        when(closing.close(stored.get(), deadline)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            verify(changes).updateGate(any(), anyLong());
            verify(changes)
                    .updatePayment(
                            argThat(value -> value.payment().state() == PaymentState.CLOSING
                                    && value.terminalEvidenceId() == null),
                            anyLong());
            return result();
        });
        serviceAt(300).progress("payment");
        verify(closing).close(stored.get(), deadline);
        verifyNoMoreInteractions(channels);
        verifyNoInteractions(submission, ids);
        verify(attempts, never()).update(any(), anyLong());
    }

    @Test
    void lostWechatSubmissionWaitsForPublicationThenKeepsTheHoldOnCloseTimeout() {
        stored.set(started(PaymentAttemptState.SUBMITTING));
        var deadline = AttemptFixtures.command().payableUntil();
        var recovery = conversions.toRecovery(stored.get(), deadline);
        var response = recovered(recovery);
        when(channels.recover(recovery)).thenReturn(response);
        when(results.recordRecovery(recovery, response)).thenReturn(result());
        serviceAt(59).progress("payment");
        verify(channels).recover(recovery);
        verifyNoInteractions(changes, closing);

        when(closing.close(stored.get(), deadline)).thenThrow(new CommonException(DEPENDENCY_UNAVAILABLE));
        assertEquals(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> serviceAt(60).progress("payment"))
                        .getResultCode());
        verify(changes)
                .updatePayment(
                        argThat(value ->
                                value.payment().state() == PaymentState.CLOSING && value.terminalEvidenceId() == null),
                        anyLong());
        verify(events, never()).publish(any(), eq(true), any());
        verifyNoInteractions(submission, ids);
        verifyNoMoreInteractions(channels);
    }

    @Test
    void actionFromAnotherExecutionEpochCannotAuthorizeClose() {
        stored.set(started(PaymentAttemptState.PENDING));
        when(actions.find("attempt")).thenReturn(Optional.of(wechatAction(2)));
        assertThrows(CommonException.class, () -> serviceAt(301).progress("payment"));
        verifyNoInteractions(changes, closing, channels, submission);
    }

    @Test
    void missingJsapiActionClosesTheOriginalAttempt() {
        stored.set(interruptedWechat(PaymentMethod.JSAPI));
        var deadline = AttemptFixtures.command().payableUntil();
        when(closing.close(stored.get(), deadline)).thenReturn(result());
        serviceAt(60).progress("payment");
        verify(closing).close(stored.get(), deadline);
        verifyNoInteractions(channels, submission, ids);
    }

    @Test
    void wechatPaymentCodeDoesNotRequireAnAction() {
        stored.set(interruptedWechat(PaymentMethod.PAYMENT_CODE));
        var recovery =
                conversions.toRecovery(stored.get(), AttemptFixtures.command().payableUntil());
        var response = recovered(recovery);
        when(channels.recover(recovery)).thenReturn(response);
        when(results.recordRecovery(recovery, response)).thenReturn(result());
        serviceAt(29).progress("payment");
        verify(channels).recover(recovery);
        verifyNoInteractions(actions, closing, changes, submission);
        when(closing.close(stored.get(), recovery.payableUntil())).thenReturn(result());
        serviceAt(30).progress("payment");
        verify(closing).close(stored.get(), recovery.payableUntil());
        verifyNoInteractions(actions, submission, ids);
    }

    private StoredPaymentAttempt interruptedWechat(PaymentMethod method) {
        return AttemptFixtures.prepared(method)
                .beginSubmission(1, "d".repeat(64), RiskDecision.notConnected(), AttemptFixtures.NOW);
    }

    private StoredPaymentAttempt interruptedLocalH5() {
        var route = new ChannelBindingRevision(
                "binding-revision",
                "merchant",
                PaymentBrand.ALIPAY,
                AccessMode.DIRECT,
                "a".repeat(64),
                "credential",
                "v1",
                new AlipayAccountIdentity("app", "seller", null, null, null),
                Set.of(PaymentMethod.H5));
        return interrupted(route, PaymentMethod.H5);
    }

    private StoredPaymentAttempt interrupted(ChannelBindingRevision route, PaymentMethod method) {
        var previous = started(PaymentAttemptState.SUBMITTING);
        var original = previous.attempt();
        var attempt = new PaymentAttempt(
                original.id(),
                original.paymentId(),
                original.attemptNo(),
                original.amount(),
                route,
                method,
                original.channelRequestNo(),
                original.state(),
                original.executionEpoch(),
                null);
        return new StoredPaymentAttempt(
                attempt,
                previous.limitOperationId(),
                previous.callerServiceId(),
                previous.requestKey(),
                previous.requestDigest(),
                previous.paymentRequestDigest(),
                null,
                previous.riskDecision(),
                previous.executionPermitHash(),
                previous.preparedAt(),
                previous.submissionStartedAt(),
                previous.riskConsultationStarted(),
                previous.rowVersion());
    }

    @Test
    void missingH5ActionIsRebuiltWithoutAnotherTicketOrChannelQuery() {
        stored.set(interruptedLocalH5());
        var original = conversions.toPrepared(stored.get());
        var url = "https://openapi.alipay.com/gateway.do?app_id=app&method=alipay.trade.wap.pay"
                + "&format=json&charset=utf-8&sign_type=RSA2&sign=AQ%3D%3D&timestamp=2026-10-22+20%3A00%3A00"
                + "&version=1.0&biz_content=%7B%22product_code%22%3A%22QUICK_WAP_WAY%22%7D";
        var artifact = new ChannelPaymentSubmission(
                original.identity(),
                original.amount(),
                null,
                new AlipayH5ChannelAction(
                        url, AttemptFixtures.command().payableUntil().withNano(0)));
        when(channels.restoreLocalH5Action(original)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return artifact;
        });

        service.progress("payment");

        verify(channels).restoreLocalH5Action(original);
        verifyNoMoreInteractions(channels);
        verifyNoInteractions(submission, closing);
        verify(results).recordSubmission(original, artifact);
    }

    @Test
    void interruptedUnionpayH5RebuildsOnlyTheOriginalLocalForm() {
        var route = new ChannelBindingRevision(
                "binding-revision",
                "merchant",
                PaymentBrand.UNIONPAY,
                AccessMode.DIRECT,
                "a".repeat(64),
                "credential",
                "v1",
                new UnionpayAccountIdentity("777290000000000"),
                Set.of(PaymentMethod.H5));
        stored.set(interrupted(route, PaymentMethod.H5));
        var original = conversions.toPrepared(stored.get());
        var form = new UnionpayH5ChannelAction(
                "https://gateway.test.95516.com/gateway/api/frontTransReq.do",
                Map.of("signature", "example"),
                AttemptFixtures.command().payableUntil().withNano(0));
        var artifact = new ChannelPaymentSubmission(original.identity(), original.amount(), null, form);
        when(channels.restoreLocalH5Action(original)).thenReturn(artifact);

        service.progress("payment");

        verify(channels).restoreLocalH5Action(original);
        verifyNoMoreInteractions(channels);
        verifyNoInteractions(submission, closing);
        verify(results).recordSubmission(original, artifact);
    }

    @Test
    void expiredH5ThatNeverExposedAnActionCanCloseWithLocalEvidence() {
        stored.set(interruptedLocalH5());
        when(codec.decode(any())).thenReturn(new PaymentFixturesCommandWithExpiredDeadline().command());
        when(ids.generate()).thenReturn("unexposed-h5");

        service.progress("payment");

        verify(attempts).update(argThat(value -> value.attempt().canSafelyReplace()), anyLong());
        verify(changes).updatePayment(argThat(value -> "unexposed-h5".equals(value.terminalEvidenceId())), anyLong());
        verifyNoInteractions(channels, closing, submission);
    }

    @Test
    void unexposedH5WithLessThanOneMinuteLeftDoesNotRetryAnImpossibleSignature() {
        stored.set(interruptedLocalH5());
        when(codec.decode(any()))
                .thenReturn(new PaymentFixturesCommandWithExpiredDeadline()
                        .command(OffsetDateTime.now(clock).plusSeconds(59)));
        when(ids.generate()).thenReturn("unexposed-h5");
        service.progress("payment");
        verify(events).publish(argThat(value -> "unexposed-h5".equals(value.terminalEvidenceId())), eq(true), any());
        verifyNoInteractions(channels, closing, submission);
    }

    @Test
    void ambiguousPublishedAlipayH5ClosePropagatesForNativeRetryWithoutReleasing() {
        stored.set(interruptedLocalH5());
        var expired = new PaymentFixturesCommandWithExpiredDeadline().command();
        when(codec.decode(any())).thenReturn(expired);
        when(actions.find("attempt")).thenReturn(Optional.of(mock(StoredPaymentAction.class)));
        when(closing.close(stored.get(), expired.payableUntil()))
                .thenReturn(new PaymentResultApplication(CONFLICT, "review", null));
        assertEquals(
                OUTCOME_UNKNOWN,
                assertThrows(CommonException.class, () -> service.progress("payment"))
                        .getResultCode());
        verify(changes)
                .updatePayment(
                        argThat(value ->
                                value.payment().state() == PaymentState.CLOSING && value.terminalEvidenceId() == null),
                        anyLong());
        verify(events, never()).publish(any(), eq(true), any());
        verifyNoInteractions(submission, ids, channels);
    }

    @Test
    void expiredH5WithAnAlreadyPublishedActionStillRequiresChannelEvidence() {
        stored.set(interruptedLocalH5());
        var payableUntil =
                new PaymentFixturesCommandWithExpiredDeadline().command().payableUntil();
        when(codec.decode(any())).thenReturn(new PaymentFixturesCommandWithExpiredDeadline().command());
        when(actions.find("attempt")).thenReturn(Optional.of(mock(StoredPaymentAction.class)));
        when(closing.close(stored.get(), payableUntil)).thenReturn(result());

        service.progress("payment");

        verify(closing).close(stored.get(), payableUntil);
        verify(attempts, never()).update(any(), anyLong());
        verifyNoInteractions(channels, submission);
    }

    @Test
    void closingPaymentDelegatesOriginalAttemptToDurableCloseRecovery() {
        var payableUntil = AttemptFixtures.command().payableUntil();
        var original = accepted.get();
        var value = new StoredPaymentAcceptance(
                original.payment().requestClose(),
                original.admissionId(),
                original.requestDigest(),
                original.callerServiceId(),
                original.intentPayload(),
                original.payloadHash(),
                null);
        accepted.set(value);
        stored.set(started(PaymentAttemptState.UNKNOWN));
        when(closing.close(stored.get(), payableUntil)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return result();
        });

        service.progress("payment");

        verify(closing).close(stored.get(), payableUntil);
        verifyNoInteractions(channels, results, submission);
    }

    @Test
    void terminalPaymentDoesNotTouchChannelOrSubmissionServices() {
        var original = accepted.get();
        var terminal = original.payment().fail(new NoCollectionEvidence("evidence", "payment", true));
        accepted.set(new StoredPaymentAcceptance(
                terminal,
                original.admissionId(),
                original.requestDigest(),
                original.callerServiceId(),
                original.intentPayload(),
                original.payloadHash(),
                "evidence"));

        service.progress("payment");

        verifyNoInteractions(channels, submission, results, closing);
        verify(attempts, never()).lock(anyString());
    }

    @Test
    void expiredNeverSubmittedPaymentIsFencedLocallyWithoutChannelCallOrCollectionEvent() {
        when(codec.decode(any())).thenReturn(new PaymentFixturesCommandWithExpiredDeadline().command());
        when(ids.generate()).thenReturn("evidence");
        var updateConverter = context.getBean(PaymentControlConverter.class);
        var currentGate = AttemptFixtures.gate(false);
        var fencedGate =
                updateConverter.withGate(currentGate, currentGate.gate().fence(1));
        doAnswer(c -> {
                    stored.set(c.getArgument(0));
                    return null;
                })
                .when(attempts)
                .update(any(), anyLong());
        doAnswer(c -> {
                    accepted.set(c.getArgument(0));
                    return null;
                })
                .when(changes)
                .updatePayment(any(), anyLong());

        service.progress("payment");

        verify(changes).updateGate(fencedGate, currentGate.rowVersion());
        verify(attempts).update(argThat(value -> value.attempt().state() == PaymentAttemptState.CLOSED), anyLong());
        verify(events).publish(any(), eq(true), any());
        verifyNoInteractions(channels);
    }

    @Test
    void localRejectionOfWinningTicketFencesAttemptAndPublishesOnlyOnce() {
        when(ids.generate()).thenReturn("local-proof");
        when(submission.prepare("payment", "attempt")).thenAnswer(c -> {
            stored.set(started(PaymentAttemptState.SUBMITTING));
            return Optional.of(new PaymentSubmissionTicket("payment", "attempt", prepared));
        });
        when(channels.submit(prepared))
                .thenThrow(new ChannelSubmissionRejected(new CommonException(ChannelResultCodeEnum.INVALID_ARGUMENT)));
        doAnswer(c -> {
                    stored.set(c.getArgument(0));
                    return null;
                })
                .when(attempts)
                .update(any(), anyLong());
        doAnswer(c -> {
                    accepted.set(c.getArgument(0));
                    return null;
                })
                .when(changes)
                .updatePayment(any(), anyLong());
        service.progress("payment");
        service.progress("payment");
        assertEquals(PaymentState.FAILED, accepted.get().payment().state());
        assertEquals("local-proof", accepted.get().terminalEvidenceId());
        assertEquals("local-proof", stored.get().attempt().noCollectionEvidenceId());
        assertTrue(stored.get().attempt().canSafelyReplace());
        verify(changes).updateGate(any(), anyLong());
        verify(events).publish(eq(accepted.get()), eq(true), any());
        verify(channels).submit(prepared);
        verifyNoInteractions(results, closing);
    }

    @Test
    void localRejectionCannotOverrideAnObservedAttempt() {
        when(submission.prepare("payment", "attempt")).thenAnswer(c -> {
            stored.set(started(PaymentAttemptState.PENDING));
            return Optional.of(new PaymentSubmissionTicket("payment", "attempt", prepared));
        });
        when(channels.submit(prepared))
                .thenThrow(new ChannelSubmissionRejected(new CommonException(ChannelResultCodeEnum.INVALID_ARGUMENT)));
        service.progress("payment");
        verifyNoInteractions(changes, events, results);
        verify(attempts, never()).update(any(), anyLong());
    }

    @Test
    void submissionFailureCannotTurnTheAlreadyStartedAttemptIntoAnotherTicket() {
        when(submission.prepare("payment", "attempt")).thenAnswer(c -> {
            stored.set(started(PaymentAttemptState.SUBMITTING));
            return Optional.of(new PaymentSubmissionTicket("payment", "attempt", prepared));
        });
        when(channels.submit(prepared)).thenThrow(new CommonException(DEPENDENCY_UNAVAILABLE));

        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> service.progress("payment"))
                        .getResultCode());

        var recovery =
                conversions.toRecovery(stored.get(), AttemptFixtures.command().payableUntil());
        var recovered = recovered(recovery);
        when(channels.recover(recovery)).thenReturn(recovered);
        when(results.recordRecovery(recovery, recovered)).thenReturn(result());
        service.progress("payment");

        verify(submission, times(1)).prepare("payment", "attempt");
        verify(channels, times(1)).submit(prepared);
        verify(channels).recover(recovery);
        verify(results).recordRecovery(recovery, recovered);
    }

    private StoredPaymentAttempt started(PaymentAttemptState target) {
        var base = AttemptFixtures.prepared()
                .beginSubmission(1, "d".repeat(64), RiskDecision.notConnected(), AttemptFixtures.NOW);
        if (target == PaymentAttemptState.SUBMITTING) {
            return base;
        }
        var kind = target == PaymentAttemptState.PENDING
                ? ChannelPaymentOutcome.Kind.ACCEPTED
                : ChannelPaymentOutcome.Kind.UNKNOWN;
        var outcome = new ChannelPaymentOutcome(
                kind, base.attempt().identity(), base.attempt().amount(), null);
        return base.applyOutcome(outcome, false);
    }

    private ChannelPaymentSubmission submitted() {
        var observation = new PaymentObservation(
                prepared.identity(),
                ChannelPaymentOutcome.Kind.ACCEPTED,
                prepared.amount(),
                null,
                null,
                PaymentObservation.Source.SUBMIT_RESPONSE,
                "submit",
                "f".repeat(64));
        return new ChannelPaymentSubmission(prepared.identity(), prepared.amount(), observation, null);
    }

    private ChannelPaymentSubmission recovered(ChannelPaymentRecovery recovery) {
        var observation = new PaymentObservation(
                recovery.identity(),
                ChannelPaymentOutcome.Kind.UNKNOWN,
                recovery.amount(),
                null,
                null,
                PaymentObservation.Source.QUERY_RESPONSE,
                "query",
                "f".repeat(64));
        return new ChannelPaymentSubmission(recovery.identity(), recovery.amount(), observation, null);
    }

    private PaymentResultApplication result() {
        return new PaymentResultApplication(APPLIED, "receipt", null);
    }

    /** Keeps the deadline fixture local so the test does not alter shared payment fixtures. */
    private static final class PaymentFixturesCommandWithExpiredDeadline {
        PaymentExecuteCommand command() {
            return command(OffsetDateTime.parse("2026-10-20T00:00:00Z"));
        }

        PaymentExecuteCommand command(OffsetDateTime deadline) {
            var original = AttemptFixtures.command();
            return new PaymentExecuteCommand(
                    original.paymentId(),
                    original.orderId(),
                    original.allocationId(),
                    original.admissionId(),
                    original.payeeMerchantId(),
                    original.amountMinor(),
                    original.currency(),
                    original.requestDigest(),
                    original.choice(),
                    original.preparedInputRef(),
                    original.admittedTerms(),
                    original.subject(),
                    deadline);
        }
    }
}
