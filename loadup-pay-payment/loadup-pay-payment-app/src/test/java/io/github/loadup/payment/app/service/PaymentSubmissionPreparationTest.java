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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.EXECUTION_PERMIT_INVALID;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INPUT_EXPIRED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.LIMIT_RESERVATION_EXPIRED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.payment.NoInteractionDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.contracts.payment.limit.LimitExecutionPermitDTO;
import io.github.loadup.contracts.payment.limit.LimitExecutionVerificationDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationState;
import io.github.loadup.payment.app.converter.PaymentChannelInputConverter;
import io.github.loadup.payment.app.converter.PaymentControlConverter;
import io.github.loadup.payment.app.converter.PaymentSubmissionConverter;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.app.port.PaymentLimitExecution;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentAttemptGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.gateway.PaymentControlGateway;
import io.github.loadup.payment.domain.gateway.RiskConsultGateway;
import io.github.loadup.payment.domain.model.GateState;
import io.github.loadup.payment.domain.model.PaymentAttemptState;
import io.github.loadup.payment.domain.model.RiskDecision;
import io.github.loadup.payment.domain.model.RiskDecisionType;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.domain.model.StoredPaymentAttempt;
import io.github.loadup.payment.domain.model.StoredPaymentGate;
import io.github.loadup.payment.execution.error.ChannelResultCodeEnum;
import io.github.loadup.payment.execution.model.NoChannelInput;
import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentSubmissionPreparationTest {
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PaymentSubmissionConverter.class.getPackageName());
    final PaymentAcceptanceGateway payments = mock(PaymentAcceptanceGateway.class);
    final PaymentControlGateway changes = mock(PaymentControlGateway.class);
    final PaymentAttemptGateway attempts = mock(PaymentAttemptGateway.class);
    final PaymentExecutionLocks locks = mock(PaymentExecutionLocks.class);
    final PaymentInputAccess inputs = mock(PaymentInputAccess.class);
    final PaymentLimitExecution limits = mock(PaymentLimitExecution.class);
    final RiskConsultGateway risk = mock(RiskConsultGateway.class);
    final PaymentAcceptanceCodec codec = mock(PaymentAcceptanceCodec.class);
    final PaymentEvents events = mock(PaymentEvents.class);
    final PaymentChannelGateway channels = mock(PaymentChannelGateway.class);
    final PaymentChannelInputConverter channelInputs = context.getBean(PaymentChannelInputConverter.class);
    final AtomicReference<StoredPaymentAcceptance> accepted = new AtomicReference<>(AttemptFixtures.accepted(true));
    final AtomicReference<StoredPaymentAttempt> stored = new AtomicReference<>(AttemptFixtures.prepared());
    final AtomicReference<StoredPaymentGate> gate = new AtomicReference<>(AttemptFixtures.gate(false));
    final PaymentAcceptanceServiceTest.UnitTransactions manager = new PaymentAcceptanceServiceTest.UnitTransactions();
    final Clock clock = mock(Clock.class);
    final PaymentSubmissionPreparation service = new PaymentSubmissionPreparation(
            payments,
            changes,
            attempts,
            locks,
            inputs,
            limits,
            risk,
            codec,
            context.getBean(PaymentSubmissionConverter.class),
            context.getBean(PaymentControlConverter.class),
            new PaymentAcceptanceTransactions(manager),
            () -> "local-no-submission-proof",
            clock,
            events,
            channels,
            channelInputs);

    LimitReservationDTO reservation(LimitReservationState state) {
        var policy = AttemptFixtures.command().admittedTerms().terms().limits();
        return new LimitReservationDTO(
                "reservation",
                "operation",
                "payment",
                state,
                policy.policyId(),
                policy.policyVersion(),
                BusinessTime.external(AttemptFixtures.NOW),
                1);
    }

    LimitExecutionPermitDTO permit() {
        return new LimitExecutionPermitDTO("operation", "payment", "attempt", 1, "e".repeat(64));
    }

    @BeforeEach
    void setup() {
        when(clock.getZone()).thenReturn(BusinessTime.zone());
        when(clock.instant())
                .thenReturn(AttemptFixtures.NOW.atZone(BusinessTime.zone()).toInstant());
        when(payments.find("payment")).thenAnswer(call -> Optional.of(accepted.get()));
        when(attempts.find("attempt")).thenAnswer(call -> Optional.of(stored.get()));
        when(attempts.lock("attempt")).thenAnswer(call -> Optional.of(stored.get()));
        when(codec.decode(any())).thenReturn(AttemptFixtures.command());
        when(inputs.openForPreparation(any(), eq("attempt"))).thenReturn(new NoInteractionDTO());
        when(codec.checksum(anyString())).thenReturn("b".repeat(64));
        when(risk.consult(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return RiskDecision.notConnected();
        });
        when(limits.reserve(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return reservation(LimitReservationState.RESERVED);
        });
        when(limits.begin(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return permit();
        });
        when(limits.verify(any())).thenReturn(new LimitExecutionVerificationDTO(true, "VALID"));
        when(locks.lock("payment", "acquire")).thenAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return PaymentExecutionBindings.locked(accepted.get(), AttemptFixtures.gate(true), gate.get());
        });
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    stored.set(call.getArgument(0));
                    return null;
                })
                .when(attempts)
                .update(any(), anyLong());
        doAnswer(call -> {
                    accepted.set(call.getArgument(0));
                    return null;
                })
                .when(changes)
                .updatePayment(any(), anyLong());
        doAnswer(call -> {
                    gate.set(call.getArgument(0));
                    return null;
                })
                .when(changes)
                .updateGate(any(), anyLong());
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Test
    void remoteRiskAndLimitPreparationPrecedeOneDurableY2Ticket() {
        var result = service.prepare("payment", "attempt").orElseThrow();
        assertEquals("attempt", result.attemptId());
        assertEquals(1, result.payment().executionEpoch());
        assertEquals(PaymentAttemptState.SUBMITTING, stored.get().attempt().state());
        assertEquals("b".repeat(64), stored.get().executionPermitHash());
        assertFalse(stored.get().toString().contains("e".repeat(64)));
        var calls = inOrder(risk, inputs, channels, limits, locks, attempts);
        calls.verify(attempts)
                .update(argThat(value -> value.riskConsultationStarted() && value.riskDecision() == null), eq(0L));
        calls.verify(risk).consult(any());
        calls.verify(attempts).update(argThat(value -> value.riskDecision() != null), eq(1L));
        calls.verify(inputs).openForPreparation(any(), eq("attempt"));
        calls.verify(channels)
                .validate(argThat(validation -> validation.input() instanceof NoChannelInput
                        && validation.method() == PaymentMethod.H5
                        && validation.subject().equals(PaymentFixtures.SUBJECT)
                        && validation.payableUntil().equals(PaymentFixtures.PAYABLE_UNTIL)));
        calls.verify(limits).reserve(any());
        calls.verify(limits).begin(argThat(value -> value.requestKey().equals("attempt/attempt")));
        calls.verify(limits).verify(any());
        calls.verify(channels).validate(any());
        calls.verify(locks).lock("payment", "acquire");
        calls.verify(inputs).bindToAttempt(any(), eq("attempt"), any());
        calls.verify(attempts).update(any(), eq(2L));
    }

    @Test
    void alreadySubmittingAttemptNeverReceivesAnotherTicketOrCallsRemoteDependencies() {
        assertTrue(service.prepare("payment", "attempt").isPresent());
        clearInvocations(risk, limits, inputs);
        assertTrue(service.prepare("payment", "attempt").isEmpty());
        verifyNoInteractions(risk, inputs);
        verify(limits, never()).reserve(any());
    }

    @Test
    void anotherWorkersCommittedY2MakesThisCallerLoseTheTicket() {
        when(limits.verify(any())).thenAnswer(call -> {
            stored.set(
                    stored.get().beginSubmission(1, "b".repeat(64), RiskDecision.notConnected(), AttemptFixtures.NOW));
            return new LimitExecutionVerificationDTO(true, "VALID");
        });
        assertTrue(service.prepare("payment", "attempt").isEmpty());
        verify(attempts, never())
                .update(argThat(value -> value.attempt().state() == PaymentAttemptState.SUBMITTING), anyLong());
        verify(inputs, never()).bindToAttempt(any(), eq("attempt"), any());
    }

    @Test
    void aFreshFencedGateViewRejectsY2WithoutBindingInputOrInventingNoCollectionEvidence() {
        var previous = gate.get();
        gate.set(new StoredPaymentGate(
                previous.id(),
                previous.payeeMerchantId(),
                previous.callerServiceId(),
                previous.gate().fence(1L),
                previous.rowVersion() + 1L));
        var failure = assertThrows(CommonException.class, () -> service.prepare("payment", "attempt"));
        assertEquals(PaymentResultCodeEnum.EXECUTION_FENCED, failure.getResultCode());
        assertEquals(PaymentAttemptState.INIT, stored.get().attempt().state());
        assertEquals(0L, stored.get().attempt().executionEpoch());
        assertEquals(PaymentState.PROCESSING, accepted.get().payment().state());
        assertNull(accepted.get().terminalEvidenceId());
        verify(inputs, never()).bindToAttempt(any(), anyString(), any());
        verify(attempts, never()).update(any(), anyLong());
        verify(changes, never()).updatePayment(any(), anyLong());
        verifyNoInteractions(events);
    }

    @Test
    void denyFencesAndFailsOnlyTheAttemptThatNeverCrossedY2() {
        when(risk.consult(any())).thenReturn(new RiskDecision(RiskDecisionType.DENY, "RULE_REJECTED", "consultation"));
        assertTrue(service.prepare("payment", "attempt").isEmpty());
        assertEquals(PaymentState.FAILED, accepted.get().payment().state());
        assertEquals(PaymentAttemptState.CLOSED, stored.get().attempt().state());
        assertEquals(GateState.FENCED, gate.get().gate().state());
        assertNotNull(accepted.get().terminalEvidenceId());
        verify(limits, never()).reserve(any());
        assertTrue(service.prepare("payment", "attempt").isEmpty());
        verify(events, times(1)).publish(eq(accepted.get()), eq(true), any());
    }

    @Test
    void windowCrossedFrom61To59SecondsIsRejectedUnderLockEvenIfProviderValidationPassed() {
        var deadline = PaymentFixtures.PAYABLE_UNTIL.toInstant();
        when(clock.instant()).thenReturn(deadline.minusSeconds(61));
        when(limits.verify(any())).thenAnswer(call -> {
            when(clock.instant()).thenReturn(deadline.minusSeconds(59));
            return new LimitExecutionVerificationDTO(true, "VALID");
        });
        assertSame(
                PaymentResultCodeEnum.PAYMENT_EXPIRED,
                assertThrows(CommonException.class, () -> service.prepare("payment", "attempt"))
                        .getResultCode());
        assertEquals(0L, stored.get().attempt().executionEpoch());
        assertEquals(PaymentState.FAILED, accepted.get().payment().state());
        assertEquals(GateState.FENCED, gate.get().gate().state());
        verify(inputs, never()).bindToAttempt(any(), anyString(), any());
        verify(events).publish(eq(accepted.get()), eq(true), any());
    }

    @Test
    void rejectedFinalValidationAfterPermitPublishesFencedFailureWithoutSubmitting() {
        doNothing()
                .doThrow(new CommonException(ChannelResultCodeEnum.INVALID_ARGUMENT))
                .when(channels)
                .validate(any());
        assertSame(
                ChannelResultCodeEnum.INVALID_ARGUMENT,
                assertThrows(CommonException.class, () -> service.prepare("payment", "attempt"))
                        .getResultCode());
        verify(limits).verify(any());
        verify(inputs, never()).bindToAttempt(any(), anyString(), any());
        assertEquals(PaymentAttemptState.CLOSED, stored.get().attempt().state());
        assertEquals(0L, stored.get().attempt().executionEpoch());
        assertEquals(PaymentState.FAILED, accepted.get().payment().state());
        assertEquals(GateState.FENCED, gate.get().gate().state());
        assertEquals("local-no-submission-proof", accepted.get().terminalEvidenceId());
        verify(events).publish(eq(accepted.get()), eq(true), any());
        verify(channels, never()).submit(any());
    }

    @Test
    void mismatchedPermitCannotCrossY2OrConsumeInput() {
        when(limits.begin(any()))
                .thenReturn(new LimitExecutionPermitDTO("other-operation", "payment", "attempt", 1, "a".repeat(64)));
        assertSame(
                EXECUTION_PERMIT_INVALID,
                assertThrows(CommonException.class, () -> service.prepare("payment", "attempt"))
                        .getResultCode());
        assertEquals(PaymentAttemptState.INIT, stored.get().attempt().state());
        verify(inputs, never()).bindToAttempt(any(), eq("attempt"), any());
        verify(channels).validate(any());
        verify(channels, never()).submit(any());
    }

    @Test
    void unsupportedChannelPreflightStopsBeforeReservationBeginAndY2() {
        var unsupported = new CommonException(ChannelResultCodeEnum.UNSUPPORTED_CAPABILITY);
        doThrow(unsupported).when(channels).validate(any());

        assertSame(
                unsupported.getResultCode(),
                assertThrows(CommonException.class, () -> service.prepare("payment", "attempt"))
                        .getResultCode());

        assertEquals(0, stored.get().attempt().executionEpoch());
        verify(inputs).openForPreparation(any(), eq("attempt"));
        verify(limits, never()).reserve(any());
        verify(limits, never()).begin(any());
        verify(channels, never()).submit(any());
    }

    @Test
    void invalidOrExpiredPreflightInputStopsBeforeChannelValidationAndY2() {
        var invalid = new CommonException(ChannelResultCodeEnum.INVALID_ARGUMENT);
        doThrow(invalid).when(inputs).openForPreparation(any(), eq("attempt"));
        assertSame(
                invalid.getResultCode(),
                assertThrows(CommonException.class, () -> service.prepare("payment", "attempt"))
                        .getResultCode());
        assertEquals(0, stored.get().attempt().executionEpoch());
        verify(channels, never()).validate(any());
        verify(limits, never()).reserve(any());
        verify(limits, never()).begin(any());
        verify(channels, never()).submit(any());
    }

    @Test
    void expiredBoundInputStopsBeforeReservationBeginAndY2() {
        doThrow(new CommonException(INPUT_EXPIRED)).when(inputs).openForPreparation(any(), eq("attempt"));

        assertSame(
                INPUT_EXPIRED,
                assertThrows(CommonException.class, () -> service.prepare("payment", "attempt"))
                        .getResultCode());

        assertEquals(0, stored.get().attempt().executionEpoch());
        verify(channels, never()).validate(any());
        verify(limits, never()).reserve(any());
        verify(limits, never()).begin(any());
        verify(channels, never()).submit(any());
    }

    @Test
    void reservationExpiryProducesOnlyLocalPreSubmissionNoCollectionProof() {
        when(limits.reserve(any())).thenReturn(reservation(LimitReservationState.EXPIRED));
        assertSame(
                LIMIT_RESERVATION_EXPIRED,
                assertThrows(CommonException.class, () -> service.prepare("payment", "attempt"))
                        .getResultCode());
        assertEquals(PaymentState.FAILED, accepted.get().payment().state());
        assertEquals(0, stored.get().attempt().executionEpoch());
        verify(limits, never()).begin(any());
    }

    @Test
    void inputExpiryRollsBackY2BeforeLocalFailureIsCommittedSeparately() {
        doThrow(new CommonException(INPUT_EXPIRED)).when(inputs).bindToAttempt(any(), eq("attempt"), any());
        assertSame(
                INPUT_EXPIRED,
                assertThrows(CommonException.class, () -> service.prepare("payment", "attempt"))
                        .getResultCode());
        assertEquals(PaymentState.FAILED, accepted.get().payment().state());
        assertEquals(0, stored.get().attempt().executionEpoch());
        assertEquals(1, manager.rollbacks);
        assertEquals(RiskDecision.notConnected(), stored.get().riskDecision());
        assertEquals(3, manager.commits);
    }

    @Test
    void outerTransactionIsRejectedBeforeAnyQuotaOrRiskRequest() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> service.prepare("payment", "attempt"))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(risk, limits, payments);
    }
}
