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
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.NOT_FOUND;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.VERSION_CONFLICT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.converter.AcquireRecoveryConverter;
import io.github.loadup.acquire.app.port.RefundBusinessStore;
import io.github.loadup.acquire.app.security.AcquireServiceActor;
import io.github.loadup.acquire.client.command.AcquireRecoveryRetryCommand;
import io.github.loadup.acquire.client.enums.AcquireRecoveryKind;
import io.github.loadup.acquire.client.query.AcquireRecoveryTaskQuery;
import io.github.loadup.acquire.domain.gateway.AcquireRecoveryRetryGateway;
import io.github.loadup.acquire.domain.gateway.AllocationRecoveryGateway;
import io.github.loadup.acquire.domain.gateway.OrderClosureGateway;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.OrderExtensionGateway;
import io.github.loadup.acquire.domain.gateway.PaymentOutcomeGateway;
import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.AcquireRecoveryRetryReceipt;
import io.github.loadup.acquire.domain.model.AllocationRecoveryCursor;
import io.github.loadup.acquire.domain.model.AllocationState;
import io.github.loadup.acquire.domain.model.OrderCloseIntent;
import io.github.loadup.acquire.domain.model.OrderPaymentAllocation;
import io.github.loadup.acquire.domain.model.PaymentIntent;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.acquire.domain.model.StoredPaymentAllocation;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskResultCodeEnum;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.event.BusinessEventTypes;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.event.acquire.OrderSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class AcquireRecoveryOperationsServiceTest {
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(AcquireRecoveryConverter.class.getPackageName());
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final AtomicReference<AcquireServiceActor> actor = new AtomicReference<>(
            new AcquireServiceActor("pay-ops", Set.of("pay:acquire:recovery:read", "pay:acquire:recovery:retry")));
    final AcquireRecoveryRetryGateway receipts = mock(AcquireRecoveryRetryGateway.class);
    final OrderCreationGateway orders = mock(OrderCreationGateway.class);
    final OrderExtensionGateway extensions = mock(OrderExtensionGateway.class);
    final OrderClosureGateway closes = mock(OrderClosureGateway.class);
    final PaymentOutcomeGateway allocations = mock(PaymentOutcomeGateway.class);
    final AllocationRecoveryGateway cursors = mock(AllocationRecoveryGateway.class);
    final AllocationRecoveryService paymentRecovery = mock(AllocationRecoveryService.class);
    final OrderClosureOperations closure = mock(OrderClosureOperations.class);
    final TaskTemplate tasks = mock(TaskTemplate.class);
    final UnitTransactions manager = new UnitTransactions();
    final OrderCreationTransactions transactions = new OrderCreationTransactions(manager);
    final Map<String, AcquireRecoveryRetryReceipt> ledger = new HashMap<>();
    final Map<String, TaskExecution> nativeTasks = new HashMap<>();
    final AtomicReference<StoredAcquireOrder> order = new AtomicReference<>();
    final AtomicReference<AllocationRecoveryCursor> cursor =
            new AtomicReference<>(AllocationRecoveryCursor.init("payment", "order", NOW));
    final StoredPaymentAllocation allocation = new StoredPaymentAllocation(
            new OrderPaymentAllocation(
                    "allocation",
                    "order",
                    "payment",
                    "merchant/" + OWNER,
                    "action",
                    "e".repeat(64),
                    Money.ofMinor(1000L, "CNY"),
                    AllocationState.HELD,
                    0L),
            OWNER,
            "original-command",
            "f".repeat(64),
            0L);
    final AcquireRecoveryOperationsService service = new AcquireRecoveryOperationsService(
            actor::get,
            receipts,
            orders,
            extensions,
            closes,
            allocations,
            cursors,
            paymentRecovery,
            closure,
            mock(RefundBusinessStore.class),
            tasks,
            context.getBean(AcquireRecoveryConverter.class),
            transactions,
            () -> "retry-receipt",
            validation.getValidator(),
            clock(NOW),
            "pay-ops");

    static StoredAcquireOrder withOrder(StoredAcquireOrder original, AcquireOrder changed) {
        return new StoredAcquireOrder(
                changed,
                original.merchantOrderNo(),
                original.subject(),
                original.admission(),
                original.admittedAt(),
                original.callerScopeHash(),
                original.snapshotId(),
                original.admissionPayload(),
                original.payloadHash());
    }

    @BeforeEach
    void setup() {
        var original = CheckoutFixtures.order(AcquireOrderState.INIT, UnpaidOrderAction.CLOSE, NOW);
        var changed = original.order()
                .reservePayment(
                        new PaymentIntent(
                                "allocation",
                                "payment",
                                "merchant/" + OWNER,
                                "action",
                                "e".repeat(64),
                                allocation.allocation().amount()),
                        NOW.minusMinutes(2));
        order.set(withOrder(original, changed.order()));
        when(orders.findOrder("order")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return Optional.of(order.get());
        });
        when(allocations.findPayment("order", "payment")).thenReturn(Optional.of(allocation));
        when(orders.lockOrder("order")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return order.get();
        });
        when(cursors.find("payment")).thenAnswer(c -> Optional.of(cursor.get()));
        when(cursors.lock("payment")).thenAnswer(c -> Optional.of(cursor.get()));
        when(allocations.lockPayment("order", "payment")).thenReturn(Optional.of(allocation));
        when(paymentRecovery.isCurrent(any(), eq(allocation), any(), eq(0L))).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return true;
        });
        when(extensions.deadlineVersion(any())).thenReturn(1L);
        when(tasks.find(anyString(), anyString()))
                .thenAnswer(c -> Optional.ofNullable(nativeTasks.get(c.getArgument(0) + "/" + c.getArgument(1))));
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    String taskId = c.getArgument(0);
                    var entry = nativeTasks.entrySet().stream()
                            .filter(candidate -> candidate.getValue().id().equals(taskId))
                            .findFirst()
                            .orElseThrow();
                    var key = entry.getKey();
                    var before = nativeTasks.get(key);
                    assertEquals(TaskStatus.FAILED, before.status());
                    nativeTasks.put(
                            key,
                            new TaskExecution(
                                    before.id(),
                                    before.taskType(),
                                    before.bizId(),
                                    NOW,
                                    TaskStatus.PENDING,
                                    0,
                                    before.maxAttempts(),
                                    null,
                                    null));
                    return null;
                })
                .when(tasks)
                .retryFailed(anyString(), anyString(), anyString());
        when(receipts.find(anyString(), anyString()))
                .thenAnswer(c -> Optional.ofNullable(ledger.get(c.getArgument(0) + "/" + c.getArgument(1))));
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    AcquireRecoveryRetryReceipt receipt = c.getArgument(0);
                    ledger.put(receipt.callerScopeHash() + "/" + receipt.requestKey(), receipt);
                    return null;
                })
                .when(receipts)
                .insert(any());
        put(AllocationRecoveryQueue.TYPE, "payment.0", NOW, TaskStatus.FAILED);
    }

    @Test
    void orderSnapshotRecoveryReusesDeliveryAndRejectsWrongKind() {
        var kind = AcquireRecoveryKind.ORDER_PROJECTION;
        var type = OrderSnapshotEvents.DELIVERY_TYPE;
        var summary = new OrderSnapshotEventDTO(
                "order",
                "merchant",
                "order-no",
                10000,
                "CNY",
                0,
                0,
                AcquireOrderState.PENDING,
                BusinessTime.external(NOW),
                BusinessTime.external(NOW),
                1,
                null,
                null,
                null,
                null,
                null,
                null);
        var event = new RefundBusinessEvents(tasks, () -> "delivery", clock(NOW))
                .envelope(BusinessEventTypes.ORDER_SNAPSHOT, "order", 1, summary);
        var task = new TaskExecution(
                "native-task",
                type,
                event.deliveryId(),
                NOW,
                TaskStatus.FAILED,
                5,
                5,
                null,
                null,
                JsonUtil.toJson(event),
                null,
                null);
        nativeTasks.put(type + "/delivery", task);
        when(tasks.find("native-task")).thenReturn(Optional.of(task));
        assertThrows(
                CommonException.class,
                () -> service.detail(
                        new AcquireRecoveryTaskQuery(AcquireRecoveryKind.REFUND_DISPATCH, "native-task", 0L)));
        assertTrue(service.detail(new AcquireRecoveryTaskQuery(kind, "native-task", 0L))
                .retryable());
        var retry = command(kind, "native-task", 0, "native-task", 5, NOW, "project", "Realtime available");
        assertEquals("RETRIED", service.retry(retry).result());
        assertEquals("RETRIED", service.retry(retry).result());
        verify(tasks).retryFailed("native-task", "pay-ops", "Realtime available");
    }

    @Test
    void projectionRecoveryReusesDeliveryAndRejectsWrongKind() {
        var kind = AcquireRecoveryKind.REFUND_PROJECTION;
        var type = RefundBusinessEvents.SUMMARY_TASK;
        var summary = new OrderRefundSummaryEventDTO("order", "merchant", "CNY", 0, 10000, 1);
        var event = new RefundBusinessEvents(tasks, () -> "delivery", clock(NOW))
                .envelope(BusinessEventTypes.ORDER_REFUND_SUMMARY, "order", 1, summary);
        var task = new TaskExecution(
                "native-task",
                type,
                event.deliveryId(),
                NOW,
                TaskStatus.FAILED,
                5,
                5,
                null,
                null,
                JsonUtil.toJson(event),
                null,
                null);
        nativeTasks.put(type + "/delivery", task);
        when(tasks.find("native-task")).thenReturn(Optional.of(task));
        assertThrows(
                CommonException.class,
                () -> service.detail(
                        new AcquireRecoveryTaskQuery(AcquireRecoveryKind.REFUND_DISPATCH, "native-task", 0L)));
        assertTrue(service.detail(new AcquireRecoveryTaskQuery(kind, "native-task", 0L))
                .retryable());
        var retry = command(kind, "native-task", 0, "native-task", 5, NOW, "project", "Realtime available");
        assertEquals("RETRIED", service.retry(retry).result());
        assertEquals("RETRIED", service.retry(retry).result());
        verify(tasks).retryFailed("native-task", "pay-ops", "Realtime available");
    }

    @AfterEach
    void close() {
        context.close();
        validation.close();
    }

    AcquireRecoveryRetryCommand command(
            AcquireRecoveryKind kind,
            String subject,
            long generation,
            String expectedId,
            int attempts,
            LocalDateTime next,
            String key,
            String reason) {
        return new AcquireRecoveryRetryCommand(
                kind, subject, generation, expectedId, attempts, BusinessTime.external(next), key, reason);
    }

    AcquireRecoveryRetryCommand command() {
        return command(
                AcquireRecoveryKind.PAYMENT_ALLOCATION,
                "payment",
                0L,
                "native-task",
                5,
                NOW,
                "operation",
                "Dependency restored");
    }

    void put(String type, String biz, LocalDateTime next, TaskStatus status) {
        nativeTasks.put(
                type + "/" + biz,
                new TaskExecution("native-task", type, biz, next, status, 5, 5, null, "secret-channel-error"));
    }

    @Test
    void detailProvidesExactPreconditionsWithoutErrorsPayloadsOrScheduling() {
        var result =
                service.detail(new AcquireRecoveryTaskQuery(AcquireRecoveryKind.PAYMENT_ALLOCATION, "payment", 0L));
        verify(orders, never()).lockOrder(anyString());
        verify(allocations, never()).lockPayment(anyString(), anyString());
        verify(cursors, never()).lock(anyString());
        assertEquals("native-task", result.nativeTaskId());
        assertEquals("FAILED", result.nativeStatus());
        assertEquals(5, result.attempts());
        assertTrue(result.retryable());
        assertTrue(result.businessCurrent());
        assertEquals(BusinessTime.external(NOW), result.nextExecuteAt());
        assertFalse(JsonUtil.toJson(result).contains("secret-channel-error"));
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
        verify(receipts, never()).insert(any());
    }

    @Test
    void retryAndAuditShareOneTransactionAndReplayNeverRetriesANewFailedCycle() {
        var first = service.retry(command());
        assertEquals("RETRIED", first.result());
        assertEquals("pay-ops", first.callerServiceId());
        assertEquals(1, ledger.size());
        var audited = ledger.values().iterator().next();
        assertEquals(5, audited.expectedAttempts());
        assertEquals(NOW, audited.expectedNextExecuteAt());
        assertEquals("order", audited.orderId());
        assertFalse(command().toString().contains(command().reason()));
        // A later cycle can fail with the same attempts count; the original request key still replays
        // its first
        // decision.
        put(AllocationRecoveryQueue.TYPE, "payment.0", NOW.plusSeconds(1), TaskStatus.FAILED);
        clearInvocations(orders, allocations, cursors, paymentRecovery, tasks);
        var replay = service.retry(command());
        assertEquals(first, replay);
        verifyNoInteractions(orders, allocations, cursors, paymentRecovery, tasks);
        assertEquals(1, manager.commits);
    }

    @Test
    void staleReadInspectionCannotAuthorizeAChangedNativeTask() {
        var view = service.detail(new AcquireRecoveryTaskQuery(AcquireRecoveryKind.PAYMENT_ALLOCATION, "payment", 0L));
        assertTrue(view.retryable());
        put(AllocationRecoveryQueue.TYPE, "payment.0", NOW.plusSeconds(1), TaskStatus.FAILED);
        assertSame(
                VERSION_CONFLICT,
                assertThrows(CommonException.class, () -> service.retry(command()))
                        .getResultCode());
        verify(orders).lockOrder("order");
        verify(allocations).lockPayment("order", "payment");
        verify(cursors).lock("payment");
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void changingTheOriginalOperationPayloadCannotResetAnotherRetryCycle() {
        service.retry(command());
        var changed = command(
                AcquireRecoveryKind.PAYMENT_ALLOCATION,
                "payment",
                0L,
                "native-task",
                5,
                NOW,
                "operation",
                "Different reason");
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.retry(changed))
                        .getResultCode());
        verify(tasks, times(1)).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void exactTaskIdAttemptsAndNativeNextTimeAreOptimisticPreconditions() {
        for (var command : List.of(
                command(
                        AcquireRecoveryKind.PAYMENT_ALLOCATION,
                        "payment",
                        0L,
                        "replacement",
                        5,
                        NOW,
                        "operation",
                        "Reason"),
                command(
                        AcquireRecoveryKind.PAYMENT_ALLOCATION,
                        "payment",
                        0L,
                        "native-task",
                        4,
                        NOW,
                        "operation",
                        "Reason"),
                command(
                        AcquireRecoveryKind.PAYMENT_ALLOCATION,
                        "payment",
                        0L,
                        "native-task",
                        5,
                        NOW.plusSeconds(1),
                        "operation",
                        "Reason"))) {
            assertSame(
                    VERSION_CONFLICT,
                    assertThrows(CommonException.class, () -> service.retry(command))
                            .getResultCode());
        }
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
        assertTrue(ledger.isEmpty());
    }

    @Test
    void onlyFailedTasksCanBeRetriedAndNativeRegistrationIsNeverInvented() {
        for (var status : List.of(TaskStatus.PENDING, TaskStatus.RUNNING, TaskStatus.SUCCEEDED, TaskStatus.CANCELLED)) {
            put(AllocationRecoveryQueue.TYPE, "payment.0", NOW, status);
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> service.retry(command()))
                            .getResultCode());
        }
        nativeTasks.clear();
        assertSame(
                NOT_FOUND,
                assertThrows(CommonException.class, () -> service.retry(command()))
                        .getResultCode());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        verify(tasks, never()).reschedule(anyString(), any());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void obsoleteOrFinanciallySettledWorkOnlyRecordsAnImmutableNoLongerNeededDecision() {
        when(paymentRecovery.isCurrent(any(), any(), any(), anyLong())).thenReturn(false);
        var result = service.retry(command());
        assertEquals("NO_LONGER_NEEDED", result.result());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
        verify(paymentRecovery, never()).handle(any());
        assertEquals(1, ledger.size());
    }

    @Test
    void aNativeRetryOrAuditFailureRollsBackTheWholeOperation() {
        doThrow(new CommonException(TaskResultCodeEnum.INVALID_STATE))
                .when(tasks)
                .retryFailed(anyString(), anyString(), anyString());
        assertSame(
                CONCURRENT_UPDATE,
                assertThrows(CommonException.class, () -> service.retry(command()))
                        .getResultCode());
        assertEquals(1, manager.rollbacks);
        assertTrue(ledger.isEmpty());
        verify(receipts, never()).insert(any());
    }

    @Test
    void auditInsertFailureCannotBeAcknowledgedAfterResettingTheNativeTask() {
        var failure = new CommonException(DEPENDENCY_UNAVAILABLE);
        doThrow(failure).when(receipts).insert(any());
        assertSame(failure, assertThrows(CommonException.class, () -> service.retry(command())));
        assertEquals(1, manager.rollbacks);
        assertEquals(0, manager.commits);
        // UnitTransactions proves callback rollback intent; database atomicity remains an unexecuted
        // integration check.
    }

    @Test
    void deadlineVersionAndOriginalClosingGenerationUseTheirOwnNativeNamespaces() {
        put(OrderDeadlineTasks.TYPE, "order.1", NOW, TaskStatus.FAILED);
        var deadline = service.detail(new AcquireRecoveryTaskQuery(AcquireRecoveryKind.ORDER_DEADLINE, "order", 1L));
        assertTrue(deadline.retryable());
        when(extensions.deadlineVersion(any())).thenReturn(2L);
        assertFalse(service.detail(new AcquireRecoveryTaskQuery(AcquireRecoveryKind.ORDER_DEADLINE, "order", 1L))
                .businessCurrent());
        order.set(withOrder(order.get(), order.get().order().requestClose()));
        var intent = new OrderCloseIntent(
                "close",
                "order",
                "merchant",
                OWNER,
                "original-close",
                "d".repeat(64),
                "MERCHANT_CLOSED",
                1L,
                NOW.minusSeconds(30),
                "",
                0L);
        when(closes.findIntent("order")).thenReturn(Optional.of(intent));
        when(closure.isCurrent(new OrderPaymentScope(OWNER), order.get(), intent, 0L))
                .thenReturn(true);
        put(OrderClosureTasks.TYPE, "order.0", NOW, TaskStatus.FAILED);
        var result = service.retry(command(
                AcquireRecoveryKind.ORDER_CLOSURE, "order", 0L, "native-task", 5, NOW, "close-retry", "Resume close"));
        assertEquals("RETRIED", result.result());
        verify(tasks).retryFailed(ArgumentMatchers.eq("native-task"), anyString(), ArgumentMatchers.eq("Resume close"));
        verify(closure, never()).resume(any(), any());
    }

    @Test
    void aFutureOriginalWakeupCannotBeAcceleratedByManualFailedRetry() {
        cursor.set(AllocationRecoveryCursor.init("payment", "order", NOW.plusSeconds(1)));
        put(AllocationRecoveryQueue.TYPE, "payment.0", NOW.plusSeconds(1), TaskStatus.FAILED);
        assertFalse(service.detail(new AcquireRecoveryTaskQuery(AcquireRecoveryKind.PAYMENT_ALLOCATION, "payment", 0L))
                .retryable());
        assertSame(
                INVALID_STATE,
                assertThrows(
                                CommonException.class,
                                () -> service.retry(command(
                                        AcquireRecoveryKind.PAYMENT_ALLOCATION,
                                        "payment",
                                        0L,
                                        "native-task",
                                        5,
                                        NOW.plusSeconds(1),
                                        "operation",
                                        "Reason")))
                        .getResultCode());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void permissionsConfiguredServiceAndNoOuterTransactionAreRequired() {
        actor.set(
                new AcquireServiceActor("payment", Set.of("pay:acquire:recovery:read", "pay:acquire:recovery:retry")));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.retry(command()))
                        .getResultCode());
        actor.set(new AcquireServiceActor("pay-ops", Set.of("pay:acquire:recovery:read")));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.retry(command()))
                        .getResultCode());
        actor.set(new AcquireServiceActor("pay-ops", Set.of("pay:acquire:recovery:retry")));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> service.retry(command()))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(receipts, orders, tasks);
    }

    @Test
    void invalidDeadlineVersionAndSubMicrosecondPreconditionsAreRejectedBeforeStorage() {
        assertSame(
                INVALID_ARGUMENT,
                assertThrows(
                                CommonException.class,
                                () -> service.detail(
                                        new AcquireRecoveryTaskQuery(AcquireRecoveryKind.ORDER_DEADLINE, "order", 0L)))
                        .getResultCode());
        assertSame(
                INVALID_ARGUMENT,
                assertThrows(
                                CommonException.class,
                                () -> service.retry(command(
                                        AcquireRecoveryKind.PAYMENT_ALLOCATION,
                                        "payment",
                                        0L,
                                        "native-task",
                                        5,
                                        NOW.plusNanos(1),
                                        "operation",
                                        "Reason")))
                        .getResultCode());
        verifyNoInteractions(receipts, orders, tasks);
    }
}
