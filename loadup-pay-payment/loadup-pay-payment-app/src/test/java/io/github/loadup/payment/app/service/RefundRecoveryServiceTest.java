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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.payment.app.model.RecoveryHandlingOutcome;
import io.github.loadup.payment.domain.gateway.RefundRecoveryGateway;
import io.github.loadup.payment.domain.model.RefundRecoveryCursor;
import io.github.loadup.payment.domain.model.StoredRefundChild;
import io.github.loadup.payment.domain.model.StoredRefundRequest;
import io.github.loadup.payment.domain.policy.RecoveryPollingPolicy;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class RefundRecoveryServiceTest {
    final RefundRecoveryGateway cursors = mock(RefundRecoveryGateway.class);
    final TaskTemplate tasks = mock(TaskTemplate.class);
    final RefundExecutionLocks locks = mock(RefundExecutionLocks.class);
    final RefundExecutionService execution = mock(RefundExecutionService.class);
    final PaymentAcceptanceServiceTest.UnitTransactions manager = new PaymentAcceptanceServiceTest.UnitTransactions();
    final PaymentAcceptanceTransactions transactions = new PaymentAcceptanceTransactions(manager);
    final AtomicReference<StoredRefundRequest> request = new AtomicReference<>(RefundResultFixtures.initial());
    final AtomicReference<RefundRecoveryCursor> cursor = new AtomicReference<>(
            RefundRecoveryCursor.init("refund", request.get().plannedAt()));
    final Clock clock = Clock.fixed(NOW.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone());
    final RefundRecoveryService recovery = new RefundRecoveryService(
            cursors, tasks, locks, execution, transactions, clock, new RecoveryPollingPolicy(30, 1800, 900, 0));
    final TaskExecution task = new TaskExecution(
            "task",
            RefundRecoveryService.TYPE,
            "refund.0",
            request.get().plannedAt(),
            TaskStatus.RUNNING,
            1,
            5,
            NOW.plusMinutes(5),
            null);

    @BeforeEach
    void setup() {
        when(locks.originalRequestId("refund")).thenReturn("request");
        when(locks.refund(any(), ArgumentMatchers.eq("refund")))
                .thenAnswer(c -> request.get().request().children().getFirst());
        when(tasks.find(RefundRecoveryService.TYPE, "refund.0")).thenReturn(Optional.of(task));
        when(locks.request("request")).thenAnswer(c -> {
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
                    assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                    assertTrue(manager.commits > 0);
                    return null;
                })
                .when(execution)
                .progress("request", "refund");
    }

    RecoveryHandlingOutcome handle() {
        return recovery.handle(task);
    }

    StoredRefundRequest terminal() {
        var value = request.get();
        var children = new ArrayList<StoredRefundChild>();
        var aggregate = value.request();
        for (var stored : value.allocations()) {
            var refund = stored.refund()
                    .beginSubmission()
                    .recordOutcome(new ChannelRefundOutcome(
                            stored.refund().id(),
                            ChannelRefundOutcome.Kind.FAILED_WITH_NO_REFUND,
                            stored.refund().amount(),
                            "proof-" + stored.refund().id()));
            children.add(new StoredRefundChild(
                    refund,
                    stored.sequenceNo(),
                    stored.original(),
                    stored.channelTransactionNo(),
                    stored.originalSucceededAt()));
            aggregate = aggregate.apply(refund);
        }
        return new StoredRefundRequest(
                aggregate,
                value.reasonCode(),
                value.requestDigest(),
                value.callerSubjectHash(),
                value.admissionId(),
                value.termsPayload(),
                value.termsHash(),
                value.plannedAt(),
                List.copyOf(children));
    }

    @Test
    void fixedPlanAndInitialWakeUpUseTheSameTransactionAndOriginalPlanningTime() {
        cursor.set(null);
        transactions.writeLocal(() -> {
            recovery.register(request.get());
            return true;
        });
        for (var child : request.get().request().children()) {
            verify(cursors)
                    .insert(RefundRecoveryCursor.init(child.id(), request.get().plannedAt()));
            verify(tasks)
                    .submit(TaskSubmission.scheduled(
                            RefundRecoveryService.TYPE,
                            child.id() + ".0",
                            request.get().plannedAt()));
        }
        assertEquals(0, cursor.get().generation());
        assertEquals(request.get().plannedAt(), cursor.get().dueAt());
        assertEquals(1, manager.commits);
        verifyNoInteractions(execution);
    }

    @Test
    void ordinaryPendingCreatesAnAtomicSuccessorRatherThanExhaustingFailureRetries() {
        assertEquals(RecoveryHandlingOutcome.CONTINUED, handle());
        assertEquals(1, cursor.get().generation());
        assertEquals(NOW.plusSeconds(30), cursor.get().dueAt());
        assertFalse(cursor.get().completed());
        verify(execution).progress("request", "refund");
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
                .progress("request", "refund");
        assertEquals(RecoveryHandlingOutcome.COMPLETED, handle());
        assertTrue(cursor.get().completed());
        assertEquals(0, cursor.get().generation());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void channelFailureLeavesTheSameGenerationForNativeRetryAndLeaseRecovery() {
        var before = cursor.get();
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(execution).progress("request", "refund");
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
                .progress("request", "refund");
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
        assertThrows(CommonException.class, () -> recovery.handle(task));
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
        var late = original.plannedAt().plusDays(1);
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
        var handler = new RefundRecoveryService(
                cursors, tasks, locks, execution, transactions, lateClock, new RecoveryPollingPolicy(30, 1800, 900, 0));
        handler.handle(delayed);
        assertSame(original, request.get());
        assertFalse(cursor.get().completed());
        assertEquals(1L, cursor.get().generation());
        assertEquals(late.plusMinutes(30), cursor.get().dueAt());
        verify(execution).progress("request", "refund");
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
                .progress("request", "refund");
        assertEquals(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, this::handle).getResultCode());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        verify(cursors, never()).update(any(), any());
        assertEquals(1, manager.commits);
        assertEquals(1, manager.rollbacks);
    }
}
