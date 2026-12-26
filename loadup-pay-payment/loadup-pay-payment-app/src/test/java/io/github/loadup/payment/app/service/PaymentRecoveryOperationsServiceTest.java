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

import static io.github.loadup.payment.app.service.AttemptFixtures.NOW;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.NOT_FOUND;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.VERSION_CONFLICT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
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
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskResultCodeEnum;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.payment.app.converter.PaymentRecoveryOperationsConverter;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.app.model.PaymentRecoveryInspection;
import io.github.loadup.payment.app.port.FailedRecoveryTaskReader;
import io.github.loadup.payment.app.security.PaymentActor;
import io.github.loadup.payment.client.command.PaymentRecoveryRetryCommand;
import io.github.loadup.payment.client.dto.PaymentRecoveryRetryDTO;
import io.github.loadup.payment.client.enums.PaymentRecoveryKind;
import io.github.loadup.payment.client.query.PaymentFailedRecoveryQuery;
import io.github.loadup.payment.client.query.PaymentRecoveryTaskQuery;
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentRecoveryGateway;
import io.github.loadup.payment.domain.gateway.PaymentRecoveryRetryGateway;
import io.github.loadup.payment.domain.gateway.RefundRecoveryGateway;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.NoCollectionEvidence;
import io.github.loadup.payment.domain.model.PaymentRecoveryCursor;
import io.github.loadup.payment.domain.model.PaymentRecoveryRetryReceipt;
import io.github.loadup.payment.domain.model.RefundRecoveryCursor;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentMatchers;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentRecoveryOperationsServiceTest {
    private static final String RETRY_REASON = "Dependency restored";

    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PaymentRecoveryOperationsConverter.class.getPackageName());
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final AtomicReference<PaymentActor> actor = new AtomicReference<>(
            new PaymentActor("pay-ops", Set.of("pay:payment:recovery:read", "pay:payment:recovery:retry")));
    final PaymentRecoveryRetryGateway receipts = mock(PaymentRecoveryRetryGateway.class);
    final PaymentAcceptanceGateway payments = mock(PaymentAcceptanceGateway.class);
    final PaymentExecutionLocks paymentLocks = mock(PaymentExecutionLocks.class);
    final PaymentRecoveryGateway paymentCursors = mock(PaymentRecoveryGateway.class);
    final ChannelRefundExecutionGateway refunds = mock(ChannelRefundExecutionGateway.class);
    final RefundRecoveryGateway refundCursors = mock(RefundRecoveryGateway.class);
    final TaskTemplate tasks = mock(TaskTemplate.class);
    final FailedRecoveryTaskReader failedTasks = mock(FailedRecoveryTaskReader.class);
    final PaymentAcceptanceServiceTest.UnitTransactions manager = new PaymentAcceptanceServiceTest.UnitTransactions();
    final AtomicReference<StoredPaymentAcceptance> accepted = new AtomicReference<>(AttemptFixtures.accepted(false));
    final AtomicReference<PaymentRecoveryCursor> cursor =
            new AtomicReference<>(PaymentRecoveryCursor.init("payment", NOW));
    final AtomicReference<ChannelRefundExecution> refund = new AtomicReference<>(RefundResultFixtures.initial());
    final AtomicReference<RefundRecoveryCursor> refundCursor = new AtomicReference<>(
            RefundRecoveryCursor.init("refund", refund.get().createdAt()));
    final AtomicInteger receiptIds = new AtomicInteger();
    final Map<String, PaymentRecoveryRetryReceipt> ledger = new HashMap<>();
    final Map<String, TaskExecution> nativeTasks = new HashMap<>();
    final PaymentRecoveryOperationsService service = new PaymentRecoveryOperationsService(
            actor::get,
            receipts,
            payments,
            paymentLocks,
            paymentCursors,
            refunds,
            refundCursors,
            tasks,
            failedTasks,
            context.getBean(PaymentRecoveryOperationsConverter.class),
            new PaymentAcceptanceTransactions(manager),
            () -> "retry-receipt-" + receiptIds.incrementAndGet(),
            validation.getValidator(),
            Clock.fixed(NOW.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone()),
            "pay-ops");

    @BeforeEach
    void setup() {
        when(payments.find("payment")).thenAnswer(c -> Optional.of(accepted.get()));
        when(paymentLocks.lock("payment", "acquire")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return PaymentExecutionBindings.locked(
                    accepted.get(), AttemptFixtures.gate(true), AttemptFixtures.gate(false));
        });
        when(paymentCursors.find("payment")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return Optional.of(cursor.get());
        });
        when(refundCursors.find("refund")).thenAnswer(c -> Optional.of(refundCursor.get()));
        when(refunds.find("refund")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return Optional.of(refund.get());
        });
        when(paymentCursors.lock("payment")).thenAnswer(c -> Optional.of(cursor.get()));
        when(refunds.lock("refund")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return refund.get();
        });
        when(refundCursors.lock("refund")).thenAnswer(c -> Optional.of(refundCursor.get()));
        when(tasks.find(anyString(), anyString()))
                .thenAnswer(c -> Optional.ofNullable(nativeTasks.get(c.getArgument(0) + "/" + c.getArgument(1))));
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    String taskId = c.getArgument(0);
                    var before = nativeTasks.values().stream()
                            .filter(task -> task.id().equals(taskId))
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("Unknown native task: " + taskId));
                    assertEquals(TaskStatus.FAILED, before.status());
                    nativeTasks.put(
                            before.taskType() + "/" + before.bizId(),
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
                    PaymentRecoveryRetryReceipt value = c.getArgument(0);
                    ledger.put(value.callerScopeHash() + "/" + value.requestKey(), value);
                    return null;
                })
                .when(receipts)
                .insert(any());
        put(PaymentRecoveryService.TYPE, "payment.0", NOW, TaskStatus.FAILED);
    }

    @AfterEach
    void close() {
        context.close();
        validation.close();
    }

    void put(String type, String biz, LocalDateTime next, TaskStatus status) {
        nativeTasks.put(
                type + "/" + biz,
                new TaskExecution(
                        type.equals(RefundRecoveryService.TYPE) ? "native-refund-task" : "native-task",
                        type,
                        biz,
                        next,
                        status,
                        5,
                        5,
                        null,
                        "private-wire-error"));
    }

    PaymentRecoveryRetryCommand command(PaymentRecoveryKind kind, String subject, String key, LocalDateTime next) {
        return new PaymentRecoveryRetryCommand(
                kind,
                subject,
                0L,
                kind == PaymentRecoveryKind.REFUND_CHILD ? "native-refund-task" : "native-task",
                5,
                BusinessTime.external(next),
                key,
                RETRY_REASON);
    }

    PaymentRecoveryRetryCommand command() {
        return command(PaymentRecoveryKind.COLLECTION, "payment", "operation", NOW);
    }

    @Test
    void initialTaskCanBeInspectedThroughTheExistingCollectionApi() {
        nativeTasks.clear();
        put(PaymentRecoveryService.INITIAL_TYPE, "payment.0", NOW, TaskStatus.FAILED);
        assertTrue(service.detail(new PaymentRecoveryTaskQuery(PaymentRecoveryKind.COLLECTION, "payment", 0L))
                .retryable());
    }

    @Test
    void collectionInspectionUsesReadSnapshotAndHidesNativeErrors() {
        var dto = service.detail(new PaymentRecoveryTaskQuery(PaymentRecoveryKind.COLLECTION, "payment", 0L));
        assertTrue(dto.retryable());
        assertEquals("native-task", dto.nativeTaskId());
        assertEquals("FAILED", dto.nativeStatus());
        assertFalse(JsonUtil.toJson(dto).contains("private-wire-error"));
        verifyNoInteractions(paymentLocks, refunds);
        verify(paymentCursors, never()).lock(anyString());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
        verifyNoInteractions(refunds, refundCursors, receipts);
    }

    @Test
    void retryAndReceiptAreAtomicAndOriginalKeyCannotResetAnotherFailedCycle() {
        var first = retry(command());
        assertEquals("RETRIED", first.result());
        verify(paymentLocks).lock("payment", "acquire");
        verify(paymentLocks, never()).lock(anyString(), eq("pay-ops"));
        assertEquals("order", ledger.values().iterator().next().orderId());
        assertEquals(1, manager.commits);
        put(PaymentRecoveryService.TYPE, "payment.0", NOW.plusSeconds(1), TaskStatus.FAILED);
        clearInvocations(payments, paymentLocks, paymentCursors, tasks);
        assertEquals(first, retry(command()));
        verifyNoInteractions(payments, paymentLocks, paymentCursors, tasks);
        assertEquals(1, manager.commits);
    }

    @Test
    void adminReadScopeCanPageCurrentFailedTasksAndCannotRetry() {
        actor.set(new PaymentActor("admin", Set.of("pay:admin:payment:recovery:read")));
        var kind = PaymentRecoveryKind.COLLECTION;
        var first = new TaskExecution(
                "native-a", PaymentRecoveryService.TYPE, "payment.0", NOW, TaskStatus.FAILED, 3, 3, null, null);
        var next = new TaskExecution(
                "native-b", PaymentRecoveryService.TYPE, "other.1", NOW, TaskStatus.FAILED, 3, 3, null, null);
        when(failedTasks.find(kind, null, 2, NOW)).thenAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return List.of(
                    new PaymentRecoveryInspection(kind, "payment", 0, "order", first, true, true),
                    new PaymentRecoveryInspection(kind, "other", 1, "order", next, true, true));
        });
        var page = service.failed(new PaymentFailedRecoveryQuery(kind, null, 1));
        assertEquals("native-a", page.nextTaskId());
        assertEquals(
                List.of("payment"),
                page.items().stream().map(item -> item.subjectId()).toList());
        assertTrue(page.items().getFirst().retryable());
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> retry(command())).getResultCode());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    private PaymentRecoveryRetryDTO retry(PaymentRecoveryRetryCommand command) {
        return service.retry(command, null);
    }

    @Test
    void adminRetryScopeReusesTheNativeTaskAndExistingReceipt() {
        actor.set(new PaymentActor("admin", Set.of("pay:admin:payment:recovery:retry")));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> retry(command())).getResultCode());
        var first = service.retry(command(), "operator-1");
        assertEquals("RETRIED", first.result());
        assertEquals("operator-1", first.operatorId());
        assertEquals("operator-1", ledger.values().iterator().next().operatorId());
        assertEquals(first, service.retry(command(), "operator-1"));
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.retry(command(), "operator-2"))
                        .getResultCode());
        verify(tasks).retryFailed("native-task", "operator-1", RETRY_REASON);
    }

    @Test
    void directOperationsServiceCannotAttributeARetryToAnAdminOperator() {
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.retry(command(), "operator-1"))
                        .getResultCode());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void refundInspectionNeverAcquiresParentRequestOrCursorWriteLocks() {
        put(RefundRecoveryService.TYPE, "refund.0", NOW, TaskStatus.FAILED);
        assertTrue(service.detail(new PaymentRecoveryTaskQuery(PaymentRecoveryKind.REFUND_CHILD, "refund", 0L))
                .retryable());
        verify(refunds).find("refund");
        verify(refundCursors).find("refund");
        verify(refunds, never()).lock(anyString());
        verifyNoInteractions(paymentLocks);
        verify(refundCursors, never()).lock(anyString());
    }

    @ParameterizedTest
    @EnumSource(
            value = PaymentRecoveryKind.class,
            names = {"FINANCIAL_DELIVERY", "PROJECTION_DELIVERY"})
    void replayRequeuesTheOriginalFailedDeliveryWithoutPaymentExecution(PaymentRecoveryKind kind) {
        var route = kind == PaymentRecoveryKind.PROJECTION_DELIVERY
                ? PaymentDeliveryRoutes.REALTIME
                : PaymentDeliveryRoutes.LIMIT;
        var task = new TaskExecution(
                "native-task", route, "delivery", NOW, TaskStatus.FAILED, 5, 5, null, null, """
                {"schemaVersion":1,"producer":"payment","deliveryId":"delivery","data":{"orderId":"order"}}
                """, null, null);
        nativeTasks.put(route + "/delivery", task);
        when(tasks.find("native-task")).thenReturn(Optional.of(task));
        when(failedTasks.lockDelivery(kind, "native-task")).thenReturn(true);

        var other = kind == PaymentRecoveryKind.PROJECTION_DELIVERY
                ? PaymentRecoveryKind.FINANCIAL_DELIVERY
                : PaymentRecoveryKind.PROJECTION_DELIVERY;
        var mismatchedKind = new PaymentRecoveryTaskQuery(other, "native-task", 0L);
        assertEquals(
                NOT_FOUND,
                assertThrows(CommonException.class, () -> service.detail(mismatchedKind))
                        .getResultCode());
        var snapshot = service.detail(new PaymentRecoveryTaskQuery(kind, "native-task", 0L));
        assertEquals(kind, snapshot.kind());
        assertEquals("delivery", snapshot.businessKey());
        assertEquals(route, snapshot.taskType());
        var command = command(kind, "native-task", "delivery-replay", NOW);
        assertEquals("RETRIED", retry(command).result());
        assertEquals("order", ledger.values().iterator().next().orderId());
        assertEquals(kind.name(), ledger.values().iterator().next().kind());
        verify(tasks).retryFailed("native-task", "pay-ops", RETRY_REASON);
        verifyNoInteractions(paymentLocks, refunds);
    }

    @Test
    void staleInspectionStillNeedsTheLockedOriginalRetryPreconditions() {
        assertTrue(service.detail(new PaymentRecoveryTaskQuery(PaymentRecoveryKind.COLLECTION, "payment", 0L))
                .retryable());
        put(PaymentRecoveryService.TYPE, "payment.0", NOW.plusSeconds(1), TaskStatus.FAILED);
        assertSame(
                VERSION_CONFLICT,
                assertThrows(CommonException.class, () -> retry(command())).getResultCode());
        verify(paymentLocks).lock("payment", "acquire");
        verify(paymentCursors).lock("payment");
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void sameKeyWithChangedPreconditionsConflictsBeforeReadingFinancialState() {
        retry(command());
        var changed = command(PaymentRecoveryKind.COLLECTION, "payment", "operation", NOW.plusSeconds(1));
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> retry(changed)).getResultCode());
        verify(tasks, times(1)).retryFailed("native-task", "pay-ops", RETRY_REASON);
    }

    @Test
    void refundDeliveryUsesRawSnapshotAndRequeuesOnlyOriginalTask() {
        var event = refund.get().snapshot();
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    return Optional.of(refund.get());
                })
                .when(refunds)
                .find(event.executionId());
        var kind = PaymentRecoveryKind.FINANCIAL_DELIVERY;
        var route = PaymentDeliveryRoutes.REFUND_ACQUIRE;
        var key = event.executionId() + "." + event.version();
        var task = new TaskExecution(
                "native-task",
                route,
                key,
                NOW,
                TaskStatus.FAILED,
                5,
                5,
                null,
                null,
                JsonUtil.toJson(event),
                null,
                null);
        nativeTasks.put(route + "/" + key, task);
        when(tasks.find("native-task")).thenReturn(Optional.of(task));
        when(failedTasks.lockDelivery(kind, "native-task")).thenReturn(true);
        assertEquals(
                "RETRIED",
                retry(command(kind, "native-task", "refund-delivery", NOW)).result());
        verify(tasks).retryFailed("native-task", "pay-ops", RETRY_REASON);
        verifyNoInteractions(paymentLocks, refundCursors);
    }

    @Test
    void refundRetryOnlyWakesItsOriginalFixedRequestAndDoesNotEnterCollectionLocks() {
        put(RefundRecoveryService.TYPE, "refund.0", NOW, TaskStatus.FAILED);
        var result = retry(command(PaymentRecoveryKind.REFUND_CHILD, "refund", "refund-operation", NOW));
        assertEquals("RETRIED", result.result());
        assertEquals("refund", result.subjectId());
        verify(tasks).retryFailed("native-refund-task", "pay-ops", RETRY_REASON);
        verifyNoInteractions(payments, paymentLocks, paymentCursors);
        var sequence = inOrder(refunds, refundCursors, tasks);
        sequence.verify(refunds).lock("refund");
        sequence.verify(refundCursors).lock("refund");
        sequence.verify(tasks).find(RefundRecoveryService.TYPE, "refund.0");
    }

    @Test
    void obsoleteAndTerminalCollectionGenerationsNeverGetAnotherWakeup() {
        cursor.set(cursor.get().schedule(NOW.plusSeconds(30), 0L));
        assertEquals("NO_LONGER_NEEDED", retry(command()).result());
        var original = accepted.get();
        accepted.set(new StoredPaymentAcceptance(
                original.payment().fail(new NoCollectionEvidence("proof", "payment", true)),
                original.admissionId(),
                original.requestDigest(),
                original.callerServiceId(),
                original.intentPayload(),
                original.payloadHash(),
                "proof"));
        cursor.set(PaymentRecoveryCursor.init("payment", NOW));
        assertEquals(
                "NO_LONGER_NEEDED",
                retry(command(PaymentRecoveryKind.COLLECTION, "payment", "terminal-operation", NOW))
                        .result());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void aCompletedCursorCannotHideAnUnfinishedFinancialAggregate() {
        cursor.set(cursor.get().finish());
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> retry(command())).getResultCode());
        assertTrue(ledger.isEmpty());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void missingTasksAndNonFailedStatesCannotBeCreatedOrRescheduledThroughOperations() {
        for (var status : List.of(TaskStatus.PENDING, TaskStatus.RUNNING, TaskStatus.SUCCEEDED, TaskStatus.CANCELLED)) {
            put(PaymentRecoveryService.TYPE, "payment.0", NOW, status);
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> retry(command())).getResultCode());
        }
        nativeTasks.clear();
        assertSame(
                NOT_FOUND,
                assertThrows(CommonException.class, () -> retry(command())).getResultCode());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        verify(tasks, never()).reschedule(anyString(), any());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void nativeIdentityCountAndNextExecutionTimeMustMatchTheObservedFailedEpisode() {
        var original = command();
        for (var wrong : List.of(
                new PaymentRecoveryRetryCommand(
                        original.kind(),
                        "payment",
                        0L,
                        "other-task",
                        5,
                        original.expectedNextExecuteAt(),
                        "operation",
                        original.reason()),
                new PaymentRecoveryRetryCommand(
                        original.kind(),
                        "payment",
                        0L,
                        "native-task",
                        4,
                        original.expectedNextExecuteAt(),
                        "operation",
                        original.reason()),
                command(PaymentRecoveryKind.COLLECTION, "payment", "operation", NOW.plusSeconds(1)))) {
            assertSame(
                    VERSION_CONFLICT,
                    assertThrows(CommonException.class, () -> retry(wrong)).getResultCode());
        }
        assertTrue(ledger.isEmpty());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void futureWakeupAndSubMicrosecondExpectationsAreRejected() {
        cursor.set(PaymentRecoveryCursor.init("payment", NOW.plusSeconds(1)));
        put(PaymentRecoveryService.TYPE, "payment.0", NOW.plusSeconds(1), TaskStatus.FAILED);
        assertSame(
                INVALID_STATE,
                assertThrows(
                                CommonException.class,
                                () -> retry(command(
                                        PaymentRecoveryKind.COLLECTION, "payment", "future", NOW.plusSeconds(1))))
                        .getResultCode());
        assertSame(
                INVALID_ARGUMENT,
                assertThrows(
                                CommonException.class,
                                () -> retry(command(
                                        PaymentRecoveryKind.COLLECTION, "payment", "fraction", NOW.plusNanos(1))))
                        .getResultCode());
        verify(tasks, never()).retryFailed(anyString(), anyString(), anyString());
    }

    @Test
    void nativeStateCompetitionAndAuditFailureCannotReturnAnAcknowledgement() {
        doThrow(new CommonException(TaskResultCodeEnum.INVALID_STATE))
                .when(tasks)
                .retryFailed(anyString(), anyString(), anyString());
        assertSame(
                CONCURRENT_UPDATE,
                assertThrows(CommonException.class, () -> retry(command())).getResultCode());
        verify(receipts, never()).insert(any());
        assertEquals(1, manager.rollbacks);
    }

    @Test
    void auditInsertFailureRollsBackTheNativeRetryTransaction() {
        var failure = new CommonException(DEPENDENCY_UNAVAILABLE);
        doThrow(failure).when(receipts).insert(any());
        assertSame(failure, assertThrows(CommonException.class, () -> retry(command())));
        assertEquals(1, manager.rollbacks);
        assertEquals(0, manager.commits);
    }

    @Test
    void recoveryPermissionDoesNotBelongToTheOrdinaryAcquireCaller() {
        actor.set(new PaymentActor("acquire", Set.of("pay:payment:recovery:read", "pay:payment:recovery:retry")));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> retry(command())).getResultCode());
        actor.set(new PaymentActor("pay-ops", Set.of("pay:payment:recovery:read")));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> retry(command())).getResultCode());
        actor.set(new PaymentActor("pay-ops", Set.of("pay:payment:recovery:retry")));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> retry(command())).getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(receipts, payments, tasks);
    }
}
