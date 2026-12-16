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

import static io.github.loadup.payment.app.service.RefundResultFixtures.NOW;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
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
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.RefundRecoveryGateway;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.RefundRecoveryCursor;
import io.github.loadup.payment.domain.policy.RecoveryPollingPolicy;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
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

class RefundRecoveryServiceTest {
    final RefundRecoveryGateway cursors = mock(RefundRecoveryGateway.class);
    final TaskTemplate tasks = mock(TaskTemplate.class);
    final ChannelRefundExecutionGateway locks = mock(ChannelRefundExecutionGateway.class);
    final RefundExecutionService execution = mock(RefundExecutionService.class);
    final TaskLeaseGuard guard = mock(TaskLeaseGuard.class);
    final PaymentAcceptanceServiceTest.UnitTransactions manager = new PaymentAcceptanceServiceTest.UnitTransactions();
    final PaymentAcceptanceTransactions transactions = new PaymentAcceptanceTransactions(manager);
    final OutboundCallDeadline deadline = mock(OutboundCallDeadline.class);
    final AtomicReference<ChannelRefundExecution> request = new AtomicReference<>(RefundResultFixtures.initial());
    final AtomicReference<RefundRecoveryCursor> cursor = new AtomicReference<>(
            RefundRecoveryCursor.init("refund", request.get().createdAt()));
    final Clock clock = Clock.fixed(NOW.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone());
    final RefundRecoveryService recovery = serviceWith(clock);
    final TaskExecution task = new TaskExecution(
            "task",
            RefundRecoveryService.TYPE,
            "refund.0",
            request.get().createdAt(),
            TaskStatus.RUNNING,
            1,
            5,
            NOW.plusMinutes(5),
            null);

    @BeforeEach
    void setup() {
        doAnswer(c -> ((Supplier<?>) c.getArgument(1)).get()).when(deadline).within(any(), any());
        when(tasks.find(RefundRecoveryService.TYPE, "refund.0")).thenReturn(Optional.of(task));
        when(locks.lock("refund")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return request.get();
        });
        when(cursors.lock("refund")).thenAnswer(c -> Optional.ofNullable(cursor.get()));
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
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
                .progress("refund");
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

    private RefundRecoveryService serviceWith(Clock serviceClock) {
        return new RefundRecoveryService(
                cursors,
                tasks,
                locks,
                execution,
                transactions,
                deadline,
                serviceClock,
                new RecoveryPollingPolicy(30, 1800, 900, 0));
    }

    private AtomicReference<TaskExecution> replaceableClaim() {
        var registered = new AtomicReference<>(task);
        when(tasks.find(RefundRecoveryService.TYPE, "refund.0")).thenAnswer(c -> Optional.ofNullable(registered.get()));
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

    ChannelRefundExecution terminal() {
        var value = request.get();
        var refund = value.refund()
                .beginSubmission()
                .recordOutcome(new ChannelRefundOutcome(
                        "refund",
                        ChannelRefundOutcome.Kind.FAILED_WITH_NO_REFUND,
                        value.refund().amount(),
                        "proof-refund"));
        return RefundResultFixtures.update(value, refund, NOW, null, null);
    }

    @Test
    void executionAndInitialWakeUpShareTheOriginalTransaction() {
        cursor.set(null);
        transactions.writeLocal(() -> {
            recovery.register(request.get());
            return true;
        });
        verify(cursors).insert(RefundRecoveryCursor.init("refund", request.get().createdAt()));
        verify(tasks)
                .submit(TaskSubmission.scheduled(
                        RefundRecoveryService.TYPE, "refund.0", request.get().createdAt()));
        assertEquals(0, cursor.get().generation());
        assertEquals(request.get().createdAt(), cursor.get().dueAt());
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
                .progress("refund");

        assertEquals(RecoveryHandlingOutcome.CONTINUED, handle());

        verify(deadline).within(ArgumentMatchers.eq(Duration.ofMillis(299_750)), any());
        verify(execution).progress("refund");
    }

    @Test
    void insufficientLeaseSkipsProgressAndKeepsCursorRetryable() {
        var insufficient = claim(task.attempts(), NOW.plusNanos(250_000_000L));
        when(tasks.find(RefundRecoveryService.TYPE, "refund.0")).thenReturn(Optional.of(insufficient));
        var before = cursor.get();

        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, this::handle).getResultCode());

        assertEquals(before, cursor.get());
        verify(execution, never()).progress("refund");
        verifyNoInteractions(deadline);
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void ordinaryPendingCreatesAnAtomicSuccessorRatherThanExhaustingFailureRetries() {
        assertEquals(RecoveryHandlingOutcome.CONTINUED, handle());
        assertEquals(1, cursor.get().generation());
        assertEquals(NOW.plusSeconds(30), cursor.get().dueAt());
        assertFalse(cursor.get().completed());
        verify(execution).progress("refund");
        verify(tasks)
                .submit(ArgumentMatchers.eq(
                        TaskSubmission.scheduled(RefundRecoveryService.TYPE, "refund.1", NOW.plusSeconds(30))));
        assertEquals(2, manager.commits);
    }

    @Test
    void oldGenerationAndCompletedCursorCannotRepeatChannelWork() {
        cursor.set(cursor.get().schedule(NOW.plusSeconds(30), 0));
        assertEquals(RecoveryHandlingOutcome.SKIPPED, handle());
        verifyNoInteractions(execution);
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void aTerminalRequestCompletesWithoutRequiringAnyChannelProvider() {
        request.set(terminal());
        handle();
        handle();
        assertTrue(cursor.get().completed());
        assertEquals(0, cursor.get().generation());
        verify(cursors, times(1)).update(any(), any());
        verifyNoInteractions(execution);
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void finalChannelResultStopsContinuationAndRetainsTheCompletedGeneration() {
        doAnswer(c -> {
                    request.set(terminal());
                    return null;
                })
                .when(execution)
                .progress("refund");
        assertEquals(RecoveryHandlingOutcome.COMPLETED, handle());
        assertTrue(cursor.get().completed());
        assertEquals(0, cursor.get().generation());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void channelFailureLeavesTheSameGenerationForNativeRetryAndLeaseRecovery() {
        var before = cursor.get();
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(execution).progress("refund");
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, this::handle).getResultCode());
        assertEquals(before, cursor.get());
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void failedSuccessorRegistrationPreventsAcknowledgingTheCurrentTaskAsSuccessful() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE))
                .when(tasks)
                .submit(ArgumentMatchers.any(TaskSubmission.class));
        assertThrows(CommonException.class, this::handle);
        assertEquals(1, manager.commits);
        assertEquals(1, manager.rollbacks);
        // The mock storage cannot prove database rollback. Both mutations join one real transaction in
        // production.
    }

    @Test
    void aDuplicateThatLosesTheGenerationRaceDoesNotRegisterAnotherSuccessor() {
        doAnswer(c -> {
                    cursor.set(cursor.get().schedule(NOW.plusSeconds(30), 0));
                    return null;
                })
                .when(execution)
                .progress("refund");
        assertEquals(RecoveryHandlingOutcome.SKIPPED, handle());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        verify(cursors, never()).update(any(), any());
    }

    @Test
    void unregisteredClaimWrongTenantAndExpiredLeaseCannotStartBusinessWork() {
        when(tasks.find(RefundRecoveryService.TYPE, "refund.0")).thenReturn(Optional.empty());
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
                NOW,
                null);
        when(tasks.find(RefundRecoveryService.TYPE, "refund.0")).thenReturn(Optional.of(expired));
        assertSame(
                INVALID_STATE, assertThrows(CommonException.class, this::handle).getResultCode());
        verifyNoInteractions(execution, locks);
    }

    @Test
    void oldUnresolvedRefundRetainsItsPlanAndOccupancyWhilePollingAtTheCeiling() {
        var original = request.get();
        var late = original.createdAt().plusDays(1);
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
        when(tasks.find(RefundRecoveryService.TYPE, task.bizId())).thenReturn(Optional.of(delayed));
        var handler = serviceWith(lateClock);
        handler.handle(delayed, guard);
        assertSame(original, request.get());
        assertFalse(cursor.get().completed());
        assertEquals(1L, cursor.get().generation());
        assertEquals(late.plusMinutes(30), cursor.get().dueAt());
        verify(execution).progress("refund");
        verify(tasks)
                .submit(ArgumentMatchers.eq(
                        TaskSubmission.scheduled(RefundRecoveryService.TYPE, "refund.1", late.plusMinutes(30))));
    }

    @Test
    void aSameGenerationDueTimeChangeDuringExecutionCannotCreateASuccessor() {
        doAnswer(call -> {
                    var before = cursor.get();
                    cursor.set(new RefundRecoveryCursor(
                            before.refundId(),
                            before.generation(),
                            before.dueAt().plusSeconds(1),
                            false));
                    return null;
                })
                .when(execution)
                .progress("refund");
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
        when(cursors.lock("refund")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            registered.set(claim(task.attempts() + 1, task.leaseUntil()));
            return Optional.of(cursor.get());
        });
        var before = cursor.get();

        assertSame(
                INVALID_STATE, assertThrows(CommonException.class, this::handle).getResultCode());

        assertSame(before, cursor.get());
        verify(execution, never()).progress("refund");
        verify(cursors, never()).update(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void expiredLeaseDuringInitialCursorLockPreventsProgressAndCursorWrites() {
        var registered = replaceableClaim();
        when(cursors.lock("refund")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            registered.set(claim(task.attempts(), NOW));
            return Optional.of(cursor.get());
        });
        var before = cursor.get();

        assertSame(
                INVALID_STATE, assertThrows(CommonException.class, this::handle).getResultCode());

        assertSame(before, cursor.get());
        verify(execution, never()).progress("refund");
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
                .progress("refund");
        var before = cursor.get();

        assertSame(
                INVALID_STATE, assertThrows(CommonException.class, this::handle).getResultCode());

        assertSame(before, cursor.get());
        verify(execution).progress("refund");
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
                    request.set(terminal());
                    registered.set(null);
                    return null;
                })
                .when(execution)
                .progress("refund");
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
        var afterOldLease = NOW.plusMinutes(10);
        var renewedLease = NOW.plusMinutes(15);
        doAnswer(c -> {
                    assertProgressRunsAfterFirstCommit();
                    when(moving.instant())
                            .thenReturn(
                                    afterOldLease.atZone(BusinessTime.zone()).toInstant());
                    registered.set(claim(task.attempts(), renewedLease));
                    return null;
                })
                .when(execution)
                .progress("refund");

        assertEquals(RecoveryHandlingOutcome.CONTINUED, serviceWith(moving).handle(task, guard));

        var successorDueAt = afterOldLease.plusSeconds(30);
        assertEquals(1, cursor.get().generation());
        assertEquals(successorDueAt, cursor.get().dueAt());
        verify(execution).progress("refund");
        verify(tasks)
                .submit(ArgumentMatchers.eq(
                        TaskSubmission.scheduled(RefundRecoveryService.TYPE, "refund.1", successorDueAt)));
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
        verify(execution, never()).progress("refund");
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
                    request.set(terminal());
                    return null;
                })
                .when(execution)
                .progress("refund");
        var before = cursor.get();

        assertSame(leaseLost, assertThrows(IllegalStateException.class, this::handle));

        assertSame(before, cursor.get());
        assertFalse(cursor.get().completed());
        verify(execution).progress("refund");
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
        verify(execution).progress("refund");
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
        ordered.verify(locks).lock("refund");
        ordered.verify(cursors).lock("refund");
        ordered.verify(guard).lock();
        ordered.verify(execution).progress("refund");
        ordered.verify(locks).lock("refund");
        ordered.verify(cursors).lock("refund");
        ordered.verify(guard).lock();
    }
}
