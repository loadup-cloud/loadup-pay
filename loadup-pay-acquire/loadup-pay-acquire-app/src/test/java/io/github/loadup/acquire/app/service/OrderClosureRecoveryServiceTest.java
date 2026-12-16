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
package io.github.loadup.acquire.app.service;

import static io.github.loadup.acquire.app.service.CheckoutFixtures.NOW;
import static io.github.loadup.acquire.app.service.CheckoutFixtures.OWNER;
import static io.github.loadup.acquire.app.service.CheckoutFixtures.UnitTransactions;
import static io.github.loadup.acquire.app.service.CheckoutFixtures.clock;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.port.OutboundCallDeadline;
import io.github.loadup.acquire.domain.gateway.OrderClosureGateway;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.model.OrderCloseIntent;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class OrderClosureRecoveryServiceTest {
    final TaskTemplate tasks = mock(TaskTemplate.class);
    final OrderCreationGateway orders = mock(OrderCreationGateway.class);
    final OrderClosureGateway closes = mock(OrderClosureGateway.class);
    final OrderClosureOperations operations = mock(OrderClosureOperations.class);
    final UnitTransactions manager = new UnitTransactions();
    final OrderCreationTransactions transactions = new OrderCreationTransactions(manager);
    final OutboundCallDeadline deadline = mock(OutboundCallDeadline.class);
    final OrderClosureRecoveryService service =
            new OrderClosureRecoveryService(tasks, orders, closes, operations, transactions, deadline, clock(NOW));
    final StoredAcquireOrder original = CheckoutFixtures.order(AcquireOrderState.INIT, UnpaidOrderAction.CLOSE, NOW);
    final StoredAcquireOrder order = new StoredAcquireOrder(
            original.order().requestClose(),
            original.merchantOrderNo(),
            original.subject(),
            original.admission(),
            original.admittedAt(),
            original.callerScopeHash(),
            original.snapshotId(),
            original.admissionPayload(),
            original.payloadHash());
    final OrderCloseIntent intent = new OrderCloseIntent(
            "close-intent",
            "order",
            "merchant",
            OWNER,
            "original-key",
            "e".repeat(64),
            "MERCHANT_CLOSED",
            1L,
            NOW.minusMinutes(1),
            "original-payment-cursor",
            3L);
    final TaskExecution task = new TaskExecution(
            "close-task", OrderClosureTasks.TYPE, "order.3", NOW, TaskStatus.RUNNING, 1, 5, NOW.plusMinutes(5), null);
    final OrderPaymentScope scope = new OrderPaymentScope(OWNER);

    @BeforeEach
    void setup() {
        doAnswer(c -> ((Supplier<?>) c.getArgument(1)).get()).when(deadline).within(any(), any());
        when(tasks.find(OrderClosureTasks.TYPE, "order.3")).thenReturn(Optional.of(task));
        when(orders.lockOrder("order")).thenReturn(order);
        when(closes.findIntent("order")).thenReturn(Optional.of(intent));
        when(operations.isCurrent(scope, order, intent, 3L)).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return true;
        });
    }

    void handle() {
        service.handle(task);
    }

    @Test
    void resumesOnlyTheOriginalIntentAfterCommittingItsLocalInspection() {
        when(operations.resume(scope, intent)).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(1, manager.commits);
            return null;
        });
        handle();
        verify(operations).resume(scope, intent);
        verify(operations, never()).close(any(), any());
        verify(operations, never()).startLocked(any(), any(), any());
    }

    @Test
    void oldGenerationOrTerminalOrderHasNoAnotherPass() {
        doReturn(false).when(operations).isCurrent(scope, order, intent, 3L);
        handle();
        verifyNoInteractions(deadline);
        verify(operations, never()).resume(any(), any());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void closeContinuationRunsUnderOneRemainingLeaseBudget() {
        var inside = new AtomicBoolean();
        doAnswer(c -> {
                    assertFalse(inside.getAndSet(true));
                    try {
                        return ((Supplier<?>) c.getArgument(1)).get();
                    } finally {
                        inside.set(false);
                    }
                })
                .when(deadline)
                .within(any(), any());
        when(operations.resume(scope, intent)).thenAnswer(c -> {
            assertTrue(inside.get());
            return null;
        });
        handle();
        verify(deadline).within(eq(Duration.ofMillis(299_750)), any());
        verify(operations).resume(scope, intent);
    }

    @Test
    void insufficientLeaseSkipsThePaymentCloseContinuation() {
        when(tasks.find(OrderClosureTasks.TYPE, "order.3"))
                .thenReturn(Optional.of(new TaskExecution(
                        "close-task",
                        OrderClosureTasks.TYPE,
                        "order.3",
                        NOW,
                        TaskStatus.RUNNING,
                        1,
                        5,
                        NOW.plusNanos(250_000_000L),
                        null)));
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, this::handle).getResultCode());
        verifyNoInteractions(deadline);
        verify(operations, never()).resume(any(), any());
    }

    @Test
    void missingNativeLeaseCannotAuthorizeCloseContinuation() {
        when(tasks.find(OrderClosureTasks.TYPE, "order.3"))
                .thenReturn(Optional.of(new TaskExecution(
                        "close-task", OrderClosureTasks.TYPE, "order.3", NOW, TaskStatus.RUNNING, 1, 5, null, null)));
        assertSame(
                INVALID_STATE, assertThrows(CommonException.class, this::handle).getResultCode());
        verifyNoInteractions(deadline, operations);
    }

    @Test
    void missingOriginalIntentCannotManufactureAClose() {
        when(closes.findIntent("order")).thenReturn(Optional.empty());
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, this::handle).getResultCode());
        verifyNoInteractions(operations);
    }
}
