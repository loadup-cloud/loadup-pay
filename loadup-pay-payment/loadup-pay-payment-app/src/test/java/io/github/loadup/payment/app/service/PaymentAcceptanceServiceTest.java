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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.EXECUTION_FENCED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.UNSUPPORTED_CAPABILITY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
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
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.converter.PaymentAcceptanceConverter;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.app.port.PaymentWriteConflictException;
import io.github.loadup.payment.app.security.PaymentActor;
import io.github.loadup.payment.client.command.PaymentExecuteCommand;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.model.GateState;
import io.github.loadup.payment.domain.model.PaymentExecutionGate;
import io.github.loadup.payment.domain.model.PaymentOrder;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.domain.model.StoredPaymentGate;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentAcceptanceServiceTest {
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PaymentAcceptanceConverter.class.getPackageName());
    final PaymentAcceptanceGateway store = mock(PaymentAcceptanceGateway.class);
    final PaymentAcceptanceCodec codec = mock(PaymentAcceptanceCodec.class);
    final AtomicReference<StoredPaymentAcceptance> stored = new AtomicReference<>();
    final AtomicReference<PaymentActor> actor =
            new AtomicReference<>(new PaymentActor("acquire", Set.of("pay:payment:accept", "pay:payment:read")));
    final UnitTransactions manager = new UnitTransactions();
    final PaymentExecutionLocks locks = mock(PaymentExecutionLocks.class);
    final PaymentActionService actions = mock(PaymentActionService.class);
    final PaymentRecoveryService recovery = mock(PaymentRecoveryService.class);
    final PaymentEvents events = mock(PaymentEvents.class);
    final AtomicInteger sequence = new AtomicInteger();
    final PaymentExecuteCommand command = PaymentFixtures.command();
    final Clock clock = Clock.fixed(Instant.parse("2026-10-22T04:00:00.123456Z"), BusinessTime.zone());
    final PaymentAcceptanceService service = new PaymentAcceptanceService(
            actor::get,
            store,
            mock(PaymentInputAccess.class),
            codec,
            context.getBean(PaymentAcceptanceConverter.class),
            new PaymentAcceptanceTransactions(manager),
            () -> "id-" + sequence.incrementAndGet(),
            validation.getValidator(),
            clock,
            "acquire",
            locks,
            actions,
            recovery,
            events);

    @BeforeEach
    void setup() {
        when(store.find(anyString())).thenAnswer(c -> Optional.ofNullable(stored.get()));
        when(codec.encode(any())).thenReturn("payload");
        when(codec.checksum(anyString())).thenReturn("c".repeat(64));
        when(codec.decode(any())).thenReturn(command);
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    stored.set(c.getArgument(0));
                    return null;
                })
                .when(store)
                .insert(any());
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertSame(stored.get(), c.getArgument(0));
                    return null;
                })
                .when(recovery)
                .register(any());
    }

    @AfterEach
    void close() {
        context.close();
        validation.close();
    }

    PaymentExecutionDTO accept(PaymentExecuteCommand value) {
        return service.accept(value);
    }

    @Test
    void acceptsOneInitPaymentAndBothOpenGatesAtomically() {
        var result = accept(command);
        assertEquals("INIT", result.state().name());
        assertNull(result.activeAttemptId());
        assertNull(result.action());
        assertEquals(
                LocalDateTime.of(2026, 10, 22, 12, 0, 0, 123456000),
                stored.get().payment().initiatedAt());
        assertEquals(1, manager.commits);
        verify(recovery, times(1)).register(eq(stored.get()));
        verify(events).publishSnapshot(eq(stored.get()), any());
        var calls = inOrder(store);
        calls.verify(store).lockParent("order");
        calls.verify(store).insertParent(argThat(g -> g.gate().state() == GateState.OPEN));
        calls.verify(store).lockPayment("payment");
        calls.verify(store)
                .insertPaymentGate(argThat(g -> "payment".equals(g.gate().paymentId())));
        calls.verify(store).insert(any());
    }

    @Test
    void replayAndDetailRetainTheOriginalOperationAndAcceptanceTimeWithoutGateWrites() {
        var first = accept(command);
        var original = stored.get();
        clearInvocations(store, recovery, events);
        assertEquals(first, accept(command));
        var locked = PaymentExecutionBindings.locked(original, AttemptFixtures.gate(true), AttemptFixtures.gate(false));
        when(locks.lock("payment", "acquire")).thenReturn(locked);
        when(actions.present(locked)).thenReturn(first);
        assertEquals(first, service.detail(new IdQuery("payment")));
        verify(locks).lock("payment", "acquire");
        verify(actions).present(locked);
        assertSame(original, stored.get());
        verify(store, never()).lockParent(anyString());
        verify(store, never()).insert(any());
        verify(recovery, never()).register(any());
        verifyNoInteractions(events);
    }

    @Test
    void unknownAcceptanceReplayUsesOriginalActionPresentationWithoutPublishingAnotherSnapshot() {
        accept(command);
        var original = stored.get();
        var root = original.payment();
        var order = new PaymentOrder(
                root.id(),
                root.orderId(),
                root.allocationId(),
                root.payeeMerchantId(),
                root.amount(),
                root.limitOperationId(),
                root.initiatedAt(),
                PaymentState.UNKNOWN,
                "attempt",
                null,
                2L);
        var unknown = new StoredPaymentAcceptance(
                order,
                original.admissionId(),
                original.requestDigest(),
                original.callerServiceId(),
                original.intentPayload(),
                original.payloadHash(),
                null);
        stored.set(unknown);
        var locked = PaymentExecutionBindings.locked(unknown, AttemptFixtures.gate(true), AttemptFixtures.gate(false));
        var presented = context.getBean(PaymentAcceptanceConverter.class).toDTO(unknown);
        when(locks.lock("payment", "acquire")).thenReturn(locked);
        when(actions.present(locked)).thenReturn(presented);
        clearInvocations(events, recovery);

        assertSame(presented, accept(command));
        verify(actions).present(locked);
        verifyNoInteractions(events, recovery);
    }

    @Test
    void initialSnapshotFailureRollsBackTheAcceptanceUnitInsteadOfReturningACommittedPayment() {
        Mockito.doThrow(new CommonException(PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE))
                .when(events)
                .publishSnapshot(any(), any());
        assertThrows(CommonException.class, () -> accept(command));
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
        // Unit counters prove propagation only; real SQL rollback remains an independent database
        // acceptance.
    }

    @Test
    void changedAmountWithTheSameSuppliedDigestCannotReplay() {
        accept(command);
        var changed = new PaymentExecuteCommand(
                command.paymentId(),
                command.orderId(),
                command.allocationId(),
                command.admissionId(),
                command.payeeMerchantId(),
                5000,
                command.currency(),
                command.requestDigest(),
                command.choice(),
                command.preparedInputRef(),
                command.admittedTerms(),
                command.subject(),
                command.payableUntil());
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> accept(changed)).getResultCode());
        verify(store, times(1)).insert(any());
    }

    @Test
    void aFencedParentRejectsLateFirstAcceptanceWithoutOpeningAnyGate() {
        when(store.lockParent("order"))
                .thenReturn(Optional.of(new StoredPaymentGate(
                        "gate",
                        "merchant",
                        "acquire",
                        PaymentExecutionGate.init("order", null).fence(2),
                        0)));
        assertSame(
                EXECUTION_FENCED,
                assertThrows(CommonException.class, () -> accept(command)).getResultCode());
        verify(store, never()).insertParent(any());
        verify(store, never()).lockPayment(anyString());
        verify(store, never()).insert(any());
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void aFencedPaymentRejectsLateAcceptanceWithoutReplacingTheTombstone() {
        when(store.lockPayment("payment"))
                .thenReturn(Optional.of(new StoredPaymentGate(
                        "gate",
                        "merchant",
                        "acquire",
                        PaymentExecutionGate.init("order", "payment").fence(1),
                        0)));
        assertSame(
                EXECUTION_FENCED,
                assertThrows(CommonException.class, () -> accept(command)).getResultCode());
        verify(store, never()).insertPaymentGate(any());
        verify(store, never()).insert(any());
    }

    @Test
    void aParentCannotBeReboundToAnotherPayee() {
        when(store.lockParent("order"))
                .thenReturn(Optional.of(new StoredPaymentGate(
                        "gate",
                        "other-merchant",
                        "acquire",
                        PaymentExecutionGate.init("order", null).open(),
                        0)));
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> accept(command)).getResultCode());
        verify(store, never()).insert(any());
    }

    @Test
    void anAllocationCannotFundAnotherPayment() {
        when(store.findAllocation("allocation"))
                .thenReturn(Optional.of(new StoredPaymentAcceptance(
                        PaymentOrder.init(
                                "other-payment",
                                "order",
                                "allocation",
                                "merchant",
                                PaymentAmounts.cnyAmount(4000, "CNY"),
                                "operation",
                                LocalDateTime.now(clock)),
                        "admission",
                        "a".repeat(64),
                        "acquire",
                        "payload",
                        "c".repeat(64),
                        null)));
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> accept(command)).getResultCode());
        verify(store, never()).insert(any());
    }

    @Test
    void anUnrelatedServiceCannotAcceptOrReadEvenWithBothPermissions() {
        actor.set(new PaymentActor("other-service", Set.of("pay:payment:accept", "pay:payment:read")));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> accept(command)).getResultCode());
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.detail(new IdQuery("payment")))
                        .getResultCode());
        verifyNoInteractions(store);
    }

    @Test
    void missingPermissionAndOuterTransactionFailBeforeAnyWrite() {
        actor.set(new PaymentActor("acquire", Set.of()));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> accept(command)).getResultCode());
        actor.set(new PaymentActor("acquire", Set.of("pay:payment:accept")));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> accept(command)).getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(store);
    }

    @Test
    void rejectsUnadaptedWechatSubjectBeforeOpeningPaymentGates() {
        var invalid = new PaymentExecuteCommand(
                command.paymentId(),
                command.orderId(),
                command.allocationId(),
                command.admissionId(),
                command.payeeMerchantId(),
                command.amountMinor(),
                command.currency(),
                command.requestDigest(),
                command.choice(),
                command.preparedInputRef(),
                command.admittedTerms(),
                "中".repeat(50),
                command.payableUntil());
        assertSame(
                INVALID_ARGUMENT,
                assertThrows(CommonException.class, () -> accept(invalid)).getResultCode());
        verify(store, never()).lockParent(anyString());
        verify(store, never()).insert(any());
        var original = accept(command);
        when(codec.decode(stored.get())).thenReturn(invalid);
        assertEquals(original, accept(invalid));
        verify(store, times(1)).insert(any());
    }

    @Test
    void missingOrMismatchedAdmittedFactsAreRejectedBeforeGateCreation() {
        var changed = new PaymentExecuteCommand(
                "payment",
                "other-order",
                "allocation",
                "admission",
                "merchant",
                4000,
                "CNY",
                "a".repeat(64),
                command.choice(),
                null,
                command.admittedTerms(),
                command.subject(),
                command.payableUntil());
        assertSame(
                INVALID_ARGUMENT,
                assertThrows(CommonException.class, () -> accept(changed)).getResultCode());
        assertSame(
                INVALID_ARGUMENT,
                assertThrows(CommonException.class, () -> accept(null)).getResultCode());
        verifyNoInteractions(store);
    }

    @Test
    void aDuplicateGateRaceRetriesOnlyAfterRollbackAndUsesTheWinningPayment() {
        doAnswer(c -> {
                    stored.set(new StoredPaymentAcceptance(
                            PaymentOrder.init(
                                    "payment",
                                    "order",
                                    "allocation",
                                    "merchant",
                                    PaymentAmounts.cnyAmount(4000, "CNY"),
                                    "winning-operation",
                                    LocalDateTime.now(clock)),
                            "admission",
                            "a".repeat(64),
                            "acquire",
                            "payload",
                            "c".repeat(64),
                            null));
                    throw new PaymentWriteConflictException("synthetic concurrent winner");
                })
                .when(store)
                .insertParent(any());
        assertEquals("payment", accept(command).paymentId());
        assertEquals("winning-operation", stored.get().payment().limitOperationId());
        assertEquals(1, manager.rollbacks);
        assertEquals(1, manager.commits);
        verify(store, never()).insert(any());
    }

    @Test
    void storageFailureRollsBackTheWholeAcceptanceBoundary() {
        doThrow(new CommonException(CONCURRENT_UPDATE)).when(store).insert(any());
        assertSame(
                CONCURRENT_UPDATE,
                assertThrows(CommonException.class, () -> accept(command)).getResultCode());
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
        // Mock ports prove the transaction boundary, not actual database row rollback.
    }

    @Test
    void recoveryRegistrationFailurePropagatesAndRollsBackTheAcceptanceTransaction() {
        doThrow(new CommonException(CONCURRENT_UPDATE)).when(recovery).register(any());
        assertSame(
                CONCURRENT_UPDATE,
                assertThrows(CommonException.class, () -> accept(command)).getResultCode());
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
        verify(store).insert(any());
        verify(recovery).register(any());
        // Mock ports prove the transaction boundary, not actual database row rollback.
    }

    @Test
    void aChoiceOutsideTheOriginalCapabilitiesIsRejectedBeforePersisting() {
        var changed = new PaymentExecuteCommand(
                command.paymentId(),
                command.orderId(),
                command.allocationId(),
                command.admissionId(),
                command.payeeMerchantId(),
                command.amountMinor(),
                command.currency(),
                command.requestDigest(),
                new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5),
                null,
                command.admittedTerms(),
                command.subject(),
                command.payableUntil());
        assertSame(
                UNSUPPORTED_CAPABILITY,
                assertThrows(CommonException.class, () -> accept(changed)).getResultCode());
        verifyNoInteractions(store);
    }

    static final class UnitTransactions extends AbstractPlatformTransactionManager {
        int commits;
        int rollbacks;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object value, TransactionDefinition definition) {
            assertEquals(
                    definition.isReadOnly()
                            ? TransactionDefinition.ISOLATION_REPEATABLE_READ
                            : TransactionDefinition.ISOLATION_READ_COMMITTED,
                    definition.getIsolationLevel());
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commits++;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbacks++;
        }
    }
}
