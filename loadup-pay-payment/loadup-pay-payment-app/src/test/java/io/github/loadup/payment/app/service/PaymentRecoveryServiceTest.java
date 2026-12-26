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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskLeaseGuard;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.payment.app.model.RecoveryHandlingOutcome;
import io.github.loadup.payment.app.port.OutboundCallDeadline;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentRecoveryGateway;
import io.github.loadup.payment.domain.model.NoCollectionEvidence;
import io.github.loadup.payment.domain.model.PaymentRecoveryCursor;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.domain.policy.RecoveryPollingPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentRecoveryServiceTest {
    final PaymentRecoveryGateway cursors = mock(PaymentRecoveryGateway.class);
    final TaskTemplate tasks = mock(TaskTemplate.class);
    final PaymentExecutionLocks locks = mock(PaymentExecutionLocks.class);
    final PaymentAcceptanceGateway payments = mock(PaymentAcceptanceGateway.class);
    final PaymentExecutionService execution = mock(PaymentExecutionService.class);
    final TaskLeaseGuard guard = mock(TaskLeaseGuard.class);
    final PaymentAcceptanceServiceTest.UnitTransactions manager = new PaymentAcceptanceServiceTest.UnitTransactions();
    final PaymentAcceptanceTransactions transactions = new PaymentAcceptanceTransactions(manager);
    final OutboundCallDeadline deadline = mock(OutboundCallDeadline.class);
    final AtomicReference<StoredPaymentAcceptance> accepted = new AtomicReference<>(AttemptFixtures.accepted(false));
    final AtomicReference<PaymentRecoveryCursor> cursor =
            new AtomicReference<>(PaymentRecoveryCursor.init("payment", AttemptFixtures.NOW));
    final Clock clock =
            Clock.fixed(AttemptFixtures.NOW.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone());
    final PaymentRecoveryService recovery = serviceWith(clock);
    final TaskExecution task = new TaskExecution(
            "task",
            PaymentRecoveryService.TYPE,
            "payment.0",
            AttemptFixtures.NOW,
            TaskStatus.RUNNING,
            1,
            5,
            AttemptFixtures.NOW.plusMinutes(5),
            null);

    @BeforeEach
    void setup() {
        doAnswer(c -> ((Supplier<?>) c.getArgument(1)).get()).when(deadline).within(any(), any());
        when(tasks.find(PaymentRecoveryService.TYPE, "payment.0")).thenReturn(Optional.of(task));
        when(payments.find("payment")).thenAnswer(c -> Optional.of(accepted.get()));
        when(locks.lock("payment", "acquire")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return PaymentExecutionBindings.locked(
                    accepted.get(), AttemptFixtures.gate(true), AttemptFixtures.gate(false));
        });
        when(cursors.lock("payment")).thenAnswer(c -> Optional.ofNullable(cursor.get()));
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertNull(cursor.get());
                    cursor.set(c.getArgument(0));
                    return null;
                })
                .when(cursors)
                .insert(any());
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertEquals(cursor.get(), c.getArgument(0));
                    cursor.set(c.getArgument(1));
                    return null;
                })
                .when(cursors)
                .update(any(), any());
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    return null;
                })
                .when(tasks)
                .submit(ArgumentMatchers.any(TaskSubmission.class));
        doAnswer(c -> {
                    assertProgressRunsAfterFirstCommit();
                    return null;
                })
                .when(execution)
                .progress("payment");
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    return null;
                })
                .when(guard)
                .lock();
    }

    RecoveryHandlingOutcome handle() {
        return recovery.handle(task, guard);
    }

    private PaymentRecoveryService serviceWith(Clock serviceClock) {
        return new PaymentRecoveryService(
                cursors,
                tasks,
                locks,
                execution,
                payments,
                transactions,
                deadline,
                serviceClock,
                new RecoveryPollingPolicy(30, 1800, 900, 0));
    }

    private AtomicReference<TaskExecution> replaceableClaim() {
        var registered = new AtomicReference<>(task);
        when(tasks.find(PaymentRecoveryService.TYPE, "payment.0"))
                .thenAnswer(c -> Optional.ofNullable(registered.get()));
        return registered;
    }

    private TaskExecution claim(int attempts, LocalDateTime leaseUntil) {
        return new TaskExecution(
                task.id(),
                task.taskType(),
                task.bizId(),
                task.nextExecuteAt(),
                task.status(),
                attempts,
                task.maxAttempts(),
                leaseUntil,
                null);
    }

    private void assertProgressRunsAfterFirstCommit() {
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        assertTrue(manager.commits > 0);
    }

    private void failGuardLockOn(int call, IllegalStateException failure) {
        var calls = new AtomicInteger();
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    if (calls.incrementAndGet() == call) {
                        throw failure;
                    }
                    return null;
                })
                .when(guard)
                .lock();
    }

    private StoredPaymentAcceptance terminalAcceptance() {
        var before = accepted.get();
        var failed = before.payment().fail(new NoCollectionEvidence("evidence", "payment", true));
        return new StoredPaymentAcceptance(
                failed,
                before.admissionId(),
                before.requestDigest(),
                before.callerServiceId(),
                before.intentPayload(),
                before.payloadHash(),
                "evidence");
    }

    @Test
    void separateInitialOnlyRegistersOneGenerationZeroClaim() {
        recovery.separateInitial(true);
        cursor.set(null);
        transactions.writeLocal(() -> {
            recovery.register(accepted.get());
            return true;
        });
        verify(tasks)
                .submit(TaskSubmission.scheduled(
                        PaymentRecoveryService.INITIAL_TYPE, "payment.0", AttemptFixtures.NOW));
        verifyNoInteractions(execution);
    }

    @Test
    void registrationRequiresAndJoinsAcceptanceTransaction() {
        cursor.set(null);
        assertSame(
                INVALID_STATE,
                assertThrows(CommonException.class, () -> recovery.register(accepted.get()))
                        .getResultCode());

        transactions.writeLocal(() -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            recovery.register(accepted.get());
            return true;
        });

        assertEquals(PaymentRecoveryCursor.init("payment", AttemptFixtures.NOW), cursor.get());
        verify(tasks)
                .submit(ArgumentMatchers.eq(
                        TaskSubmission.scheduled(PaymentRecoveryService.TYPE, "payment.0", AttemptFixtures.NOW)));
        assertEquals(1, manager.commits);
        verifyNoInteractions(execution);
    }

    @Test
    void progressRunsInsideTheRemainingLeaseBudget() {
        var inDeadline = new AtomicBoolean();
        doAnswer(c -> {
                    inDeadline.set(true);
                    try {
                        return ((Supplier<?>) c.getArgument(1)).get();
                    } finally {
                        inDeadline.set(false);
                    }
                })
                .when(deadline)
                .within(any(), any());
        doAnswer(c -> {
                    assertProgressRunsAfterFirstCommit();
                    assertTrue(inDeadline.get());
                    return null;
                })
                .when(execution)
                .progress("payment");

        assertEquals(RecoveryHandlingOutcome.CONTINUED, handle());

        verify(deadline).within(ArgumentMatchers.eq(Duration.ofMillis(299_750)), any());
        verify(execution).progress("payment");
    }

    @Test
    void insufficientLeaseSkipsProgressAndKeepsCursorRetryable() {
        var insufficient = claim(task.attempts(), AttemptFixtures.NOW.plusNanos(250_000_000L));
        when(tasks.find(PaymentRecoveryService.TYPE, "payment.0")).thenReturn(Optional.of(insufficient));
        var before = cursor.get();

        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, this::handle).getResultCode());

        assertEquals(before, cursor.get());
        verify(execution, never()).progress("payment");
        verifyNoInteractions(deadline);
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void initialClaimHandsOffToRegularRecoveryAfterOneExecution() {
        var first = new TaskExecution(
                task.id(),
                PaymentRecoveryService.INITIAL_TYPE,
                task.bizId(),
                task.nextExecuteAt(),
                TaskStatus.RUNNING,
                task.attempts(),
                task.maxAttempts(),
                task.leaseUntil(),
                null);
        when(tasks.find(first.taskType(), first.bizId())).thenReturn(Optional.of(first));
        assertEquals(RecoveryHandlingOutcome.CONTINUED, recovery.handle(first, guard));
        verify(execution).progress("payment");
        verify(tasks)
                .submit(TaskSubmission.scheduled(
                        PaymentRecoveryService.TYPE, "payment.1", AttemptFixtures.NOW.plusSeconds(30)));
    }

    @Test
    void validPendingTaskRunsExecutionThenCommitsDistinctSuccessorCursor() {
        assertEquals(RecoveryHandlingOutcome.CONTINUED, handle());

        assertEquals(1, cursor.get().generation());
        assertEquals(AttemptFixtures.NOW.plusSeconds(30), cursor.get().dueAt());
        assertFalse(cursor.get().completed());
        verify(execution).progress("payment");
        verify(tasks)
                .submit(ArgumentMatchers.eq(TaskSubmission.scheduled(
                        PaymentRecoveryService.TYPE, "payment.1", AttemptFixtures.NOW.plusSeconds(30))));
        assertEquals(2, manager.commits);
    }

    @Test
    void staleGenerationAndTerminalPaymentDoNotStartExecution() {
        cursor.set(cursor.get().schedule(AttemptFixtures.NOW.plusSeconds(30), 0));
        assertEquals(RecoveryHandlingOutcome.SKIPPED, handle());
        verifyNoInteractions(execution);
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));

        accepted.set(terminalAcceptance());
        cursor.set(PaymentRecoveryCursor.init("payment", AttemptFixtures.NOW));
        clearInvocations(cursors, tasks, execution);
        assertEquals(RecoveryHandlingOutcome.SKIPPED, handle());
        assertTrue(cursor.get().completed());
        verifyNoInteractions(execution);
        verify(cursors).update(any(), argThat(PaymentRecoveryCursor::completed));
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void taskClaimTenantAndLeaseAreValidatedBeforeBusinessWork() {
        when(tasks.find(PaymentRecoveryService.TYPE, "payment.0")).thenReturn(Optional.empty());
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, this::handle).getResultCode());
        assertThrows(CommonException.class, () -> recovery.handle(task, guard));

        var expired = new TaskExecution(
                task.id(),
                task.taskType(),
                task.bizId(),
                task.nextExecuteAt(),
                task.status(),
                task.attempts(),
                task.maxAttempts(),
                AttemptFixtures.NOW,
                null);
        when(tasks.find(PaymentRecoveryService.TYPE, "payment.0")).thenReturn(Optional.of(expired));
        assertSame(
                INVALID_STATE, assertThrows(CommonException.class, this::handle).getResultCode());
        verifyNoInteractions(execution, payments, locks);
    }

    @Test
    void executionFailureKeepsCursorGenerationAndPropagatesForNativeRetry() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(execution).progress("payment");
        var before = cursor.get();

        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, this::handle).getResultCode());

        assertEquals(before, cursor.get());
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void oldUnresolvedPaymentBacksOffWithoutFinishingOrChangingItsRequest() {
        var late = AttemptFixtures.NOW.plusDays(1);
        var lateClock = Clock.fixed(late.atZone(clock.getZone()).toInstant(), clock.getZone());
        var delayed = new TaskExecution(
                task.id(),
                task.taskType(),
                task.bizId(),
                task.nextExecuteAt(),
                task.status(),
                task.attempts(),
                task.maxAttempts(),
                late.plusMinutes(5),
                null);
        when(tasks.find(PaymentRecoveryService.TYPE, task.bizId())).thenReturn(Optional.of(delayed));
        var handler = serviceWith(lateClock);
        var original = accepted.get();
        handler.handle(delayed, guard);
        assertSame(original, accepted.get());
        assertFalse(cursor.get().completed());
        assertEquals(1L, cursor.get().generation());
        assertEquals(late.plusMinutes(30), cursor.get().dueAt());
        verify(execution).progress("payment");
        verify(tasks)
                .submit(ArgumentMatchers.eq(
                        TaskSubmission.scheduled(PaymentRecoveryService.TYPE, "payment.1", late.plusMinutes(30))));
    }

    @Test
    void finalExecutionReportsCompletionOnlyAfterTheCursorTransactionCommits() {
        doAnswer(call -> {
                    accepted.set(terminalAcceptance());
                    return null;
                })
                .when(execution)
                .progress("payment");
        assertEquals(RecoveryHandlingOutcome.COMPLETED, handle());
        assertTrue(cursor.get().completed());
        assertEquals(2, manager.commits);
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void aSameGenerationDueTimeChangeDuringExecutionCannotCreateASuccessor() {
        doAnswer(call -> {
                    var before = cursor.get();
                    cursor.set(new PaymentRecoveryCursor(
                            before.paymentId(),
                            before.generation(),
                            before.dueAt().plusSeconds(1),
                            false));
                    return null;
                })
                .when(execution)
                .progress("payment");
        assertEquals(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, this::handle).getResultCode());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        verify(cursors, never()).update(any(), any());
        assertEquals(1, manager.commits);
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void claimTakeoverDuringInitialCursorLockPreventsProgressAndCursorWrites() {
        var registered = replaceableClaim();
        when(cursors.lock("payment")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            registered.set(claim(task.attempts() + 1, task.leaseUntil()));
            return Optional.of(cursor.get());
        });
        var before = cursor.get();

        assertSame(
                INVALID_STATE, assertThrows(CommonException.class, this::handle).getResultCode());

        assertSame(before, cursor.get());
        verify(execution, never()).progress("payment");
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void expiredLeaseDuringInitialCursorLockPreventsProgressAndCursorWrites() {
        var registered = replaceableClaim();
        when(cursors.lock("payment")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            registered.set(claim(task.attempts(), AttemptFixtures.NOW));
            return Optional.of(cursor.get());
        });
        var before = cursor.get();

        assertSame(
                INVALID_STATE, assertThrows(CommonException.class, this::handle).getResultCode());

        assertSame(before, cursor.get());
        verify(execution, never()).progress("payment");
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void claimTakeoverDuringProgressPreventsCursorUpdateAndSuccessor() {
        var registered = replaceableClaim();
        doAnswer(c -> {
                    assertProgressRunsAfterFirstCommit();
                    registered.set(claim(task.attempts() + 1, task.leaseUntil()));
                    return null;
                })
                .when(execution)
                .progress("payment");
        var before = cursor.get();

        assertSame(
                INVALID_STATE, assertThrows(CommonException.class, this::handle).getResultCode());

        assertSame(before, cursor.get());
        verify(execution).progress("payment");
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        assertEquals(1, manager.commits);
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void terminalPersistenceWithMissingClaimDuringProgressIsSnapshotInvalid() {
        var registered = replaceableClaim();
        doAnswer(c -> {
                    assertProgressRunsAfterFirstCommit();
                    accepted.set(terminalAcceptance());
                    registered.set(null);
                    return null;
                })
                .when(execution)
                .progress("payment");
        var before = cursor.get();

        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, this::handle).getResultCode());

        assertEquals(before, cursor.get());
        assertFalse(cursor.get().completed());
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        assertEquals(1, manager.commits);
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void sameAttemptLeaseRenewalDuringProgressContinues() {
        var registered = replaceableClaim();
        var moving = mock(Clock.class);
        when(moving.getZone()).thenReturn(BusinessTime.zone());
        when(moving.instant()).thenReturn(clock.instant());
        var afterOldLease = AttemptFixtures.NOW.plusMinutes(10);
        var renewedLease = AttemptFixtures.NOW.plusMinutes(15);
        doAnswer(c -> {
                    assertProgressRunsAfterFirstCommit();
                    when(moving.instant())
                            .thenReturn(
                                    afterOldLease.atZone(BusinessTime.zone()).toInstant());
                    registered.set(claim(task.attempts(), renewedLease));
                    return null;
                })
                .when(execution)
                .progress("payment");

        assertEquals(RecoveryHandlingOutcome.CONTINUED, serviceWith(moving).handle(task, guard));

        var successorDueAt = afterOldLease.plusSeconds(30);
        assertEquals(1, cursor.get().generation());
        assertEquals(successorDueAt, cursor.get().dueAt());
        verify(execution).progress("payment");
        verify(tasks)
                .submit(ArgumentMatchers.eq(
                        TaskSubmission.scheduled(PaymentRecoveryService.TYPE, "payment.1", successorDueAt)));
        assertEquals(2, manager.commits);
        assertEquals(0, manager.rollbacks);
    }

    @Test
    void firstGuardLockFailureStopsBeforeProgressWritesOrSuccessor() {
        var leaseLost = new IllegalStateException("Task lease lost");
        failGuardLockOn(1, leaseLost);
        var before = cursor.get();

        assertSame(leaseLost, assertThrows(IllegalStateException.class, this::handle));

        assertSame(before, cursor.get());
        verify(execution, never()).progress("payment");
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        verify(guard).lock();
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void secondGuardLockFailureRollsBackWithoutCompletingCurrentTerminalSnapshot() {
        var leaseLost = new IllegalStateException("Task lease lost");
        failGuardLockOn(2, leaseLost);
        doAnswer(c -> {
                    accepted.set(terminalAcceptance());
                    return null;
                })
                .when(execution)
                .progress("payment");
        var before = cursor.get();

        assertSame(leaseLost, assertThrows(IllegalStateException.class, this::handle));

        assertSame(before, cursor.get());
        assertFalse(cursor.get().completed());
        verify(execution).progress("payment");
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        verify(guard, times(2)).lock();
        assertEquals(1, manager.commits);
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void secondGuardLockFailureRollsBackWithoutSchedulingSuccessor() {
        var leaseLost = new IllegalStateException("Task lease lost");
        failGuardLockOn(2, leaseLost);
        var before = cursor.get();

        assertSame(leaseLost, assertThrows(IllegalStateException.class, this::handle));

        assertSame(before, cursor.get());
        verify(execution).progress("payment");
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        verify(guard, times(2)).lock();
        assertEquals(1, manager.commits);
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void guardLocksAfterBusinessAndCursorInBothTransactionsAroundProgress() {
        assertEquals(RecoveryHandlingOutcome.CONTINUED, handle());

        var ordered = inOrder(locks, cursors, guard, execution);
        ordered.verify(locks).lock("payment", "acquire");
        ordered.verify(cursors).lock("payment");
        ordered.verify(guard).lock();
        ordered.verify(execution).progress("payment");
        ordered.verify(locks).lock("payment", "acquire");
        ordered.verify(cursors).lock("payment");
        ordered.verify(guard).lock();
    }
}
