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

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.port.MerchantNotificationTransport;
import io.github.loadup.acquire.client.enums.MerchantNotificationState;
import io.github.loadup.acquire.domain.gateway.MerchantNotificationGateway;
import io.github.loadup.acquire.domain.model.MerchantNotificationDelivery;
import io.github.loadup.acquire.domain.model.MerchantNotificationPolicy;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class MerchantNotificationServiceTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 21, 12, 0);
    private static final String TENANT = "tenant";
    private static final String BODY = "frozen merchant event body";
    private static final String DIGEST = "a".repeat(64);
    private static final String ROUTE = "b".repeat(64);
    private static final String CHANGED_ROUTE = "c".repeat(64);

    private final MerchantNotificationGateway deliveries = mock(MerchantNotificationGateway.class);
    private final MerchantNotificationTransport transport = mock(MerchantNotificationTransport.class);
    private final TaskTemplate tasks = mock(TaskTemplate.class);
    private final CheckoutFixtures.UnitTransactions manager = new CheckoutFixtures.UnitTransactions();
    private final OrderCreationTransactions transactions = new OrderCreationTransactions(manager);
    private final AtomicReference<MerchantNotificationDelivery> current = new AtomicReference<>();
    private final Map<String, TaskExecution> nativeTasks = new HashMap<>();
    private final ArrayList<String> operations = new ArrayList<>();

    private static TaskExecution runningTask(
            String bizId, LocalDateTime nextExecuteAt, String id, int attempts, LocalDateTime leaseUntil) {
        return new TaskExecution(
                id,
                MerchantNotificationService.TYPE,
                bizId,
                nextExecuteAt,
                TaskStatus.RUNNING,
                attempts,
                5,
                leaseUntil,
                null);
    }

    private static MerchantNotificationDelivery delivery(MerchantNotificationPolicy policy) {
        return delivery(policy, "PaymentSucceeded");
    }

    private static MerchantNotificationDelivery delivery(MerchantNotificationPolicy policy, String type) {
        return MerchantNotificationDelivery.init(
                "delivery", "event", "order", "merchant", type, "payment", 7, BODY, DIGEST, policy, NOW, NOW);
    }

    private static MerchantNotificationPolicy policy(long initialSeconds, int maxAttempts, long windowSeconds) {
        return new MerchantNotificationPolicy(
                "target", "signing-key", 1000, initialSeconds, BigDecimal.ONE, 60, maxAttempts, windowSeconds);
    }

    @BeforeEach
    void setup() {
        current.set(delivery(policy(5, 5, 3600)));
        when(deliveries.lock("delivery")).thenAnswer(call -> Optional.of(current.get()));
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertEquals(current.get(), call.getArgument(0));
                    current.set(call.getArgument(1));
                    operations.add("update:" + current.get().state());
                    return null;
                })
                .when(deliveries)
                .update(ArgumentMatchers.any(), ArgumentMatchers.any());
        when(tasks.find(eq(MerchantNotificationService.TYPE), anyString()))
                .thenAnswer(call -> Optional.ofNullable(nativeTasks.get(call.getArgument(1))));
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    TaskSubmission submission = call.getArgument(0);
                    operations.add("register:" + submission.bizId());
                    return null;
                })
                .when(tasks)
                .submit(ArgumentMatchers.any(TaskSubmission.class));
        when(transport.fingerprint(ArgumentMatchers.any())).thenReturn(ROUTE);
        when(transport.send(ArgumentMatchers.any(), ArgumentMatchers.any())).thenReturn(false);
    }

    @AfterEach
    void clearTransactionState() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
    }

    @Test
    void registersSuccessorBeforeSendingAndFalseAcknowledgementLeavesDeliveryPending() {
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusMinutes(1));
        nativeTasks.put(task.bizId(), task);
        when(transport.send(ArgumentMatchers.any(), ArgumentMatchers.any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(MerchantNotificationState.PENDING, current.get().state());
            assertTrue(operations.stream().anyMatch(value -> value.startsWith("register:delivery:1")));
            operations.add("send");
            return false;
        });

        invoke(task, service(NOW));

        assertEquals(MerchantNotificationState.PENDING, current.get().state());
        assertEquals(1, current.get().attemptCount());
        assertEquals(BODY, current.get().body());
        assertEquals(ROUTE, current.get().routeFingerprint());
        assertTrue(operations.indexOf("register:delivery:1") < operations.indexOf("send"));
        verify(tasks)
                .submit(ArgumentMatchers.eq(TaskSubmission.scheduled(
                        MerchantNotificationService.TYPE,
                        "delivery:1",
                        current.get().nextAttemptAt())));
    }

    @Test
    void acknowledgesOnlyAfterTheTransportReturnsOutsideTheTransaction() {
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusMinutes(1));
        nativeTasks.put(task.bizId(), task);
        when(transport.send(ArgumentMatchers.any(), ArgumentMatchers.any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(MerchantNotificationState.PENDING, current.get().state());
            operations.add("send");
            return true;
        });

        invoke(task, service(NOW));

        assertEquals(MerchantNotificationState.ACKED, current.get().state());
        assertEquals(1, current.get().attemptCount());
        assertEquals(NOW, current.get().acknowledgedAt());
        assertTrue(operations.indexOf("send") < operations.indexOf("update:ACKED"));
    }

    @Test
    void duplicateNativeGenerationCannotSendAfterItsCursorWasAdvanced() {
        var first = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusMinutes(1));
        nativeTasks.put(first.bizId(), first);
        invoke(first, service(NOW));
        var duplicate = runningTask("delivery:0", NOW, "native-0-reclaimed", 2, NOW.plusMinutes(1));
        nativeTasks.put(duplicate.bizId(), duplicate);

        invoke(duplicate, service(NOW.plusSeconds(1)));

        assertEquals(1, current.get().attemptCount());
        verify(transport, times(1)).send(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void mismatchedRegisteredTaskAndExpiredLeaseAreRejectedBeforeDeliveryReads() {
        var presented = runningTask("delivery:0", NOW, "presented", 1, NOW.plusMinutes(1));
        nativeTasks.put(presented.bizId(), runningTask("delivery:0", NOW, "registered", 1, NOW.plusMinutes(1)));

        assertSame(
                INVALID_STATE,
                assertThrows(CommonException.class, () -> invoke(presented, service(NOW)))
                        .getResultCode());

        var expired = runningTask("delivery:0", NOW, "expired", 1, NOW);
        nativeTasks.put(expired.bizId(), expired);
        assertSame(
                INVALID_STATE,
                assertThrows(CommonException.class, () -> invoke(expired, service(NOW)))
                        .getResultCode());
        verify(deliveries, never()).lock(eq("delivery"));
        verify(transport, never()).send(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void exhaustedAttemptLimitAndExpiredWindowDoNotSend() {
        var oneAttempt = policy(5, 1, 3600);
        current.set(delivery(oneAttempt).begin(NOW, ROUTE));
        var atLimit = runningTask("delivery:1", current.get().nextAttemptAt(), "native-limit", 1, NOW.plusMinutes(1));
        nativeTasks.put(atLimit.bizId(), atLimit);

        invoke(atLimit, service(atLimit.nextExecuteAt()));
        assertEquals(MerchantNotificationState.EXHAUSTED, current.get().state());
        verify(transport, never()).send(ArgumentMatchers.any(), ArgumentMatchers.any());

        current.set(delivery(policy(5, 5, 1)));
        var expired = runningTask("delivery:0", NOW, "native-expired-window", 1, NOW.plusMinutes(1));
        nativeTasks.put(expired.bizId(), expired);
        invoke(expired, service(NOW.plusSeconds(1)));
        assertEquals(MerchantNotificationState.EXHAUSTED, current.get().state());
        verify(transport, never()).send(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void busyMerchantAdvancesOnlyTheTaskKeyAndKeepsLateAckInWindow() {
        var sending = delivery(policy(5, 5, 3600)).begin(NOW, ROUTE);
        var delayed = sending.defer(sending.nextAttemptAt());
        assertEquals(2, delayed.rowVersion());
        assertEquals(1, delayed.attemptCount());
        assertTrue(delayed.sameWindowAs(sending));
        assertEquals(sending.nextAttemptAt().plusSeconds(1), delayed.nextAttemptAt());
        assertFalse(delayed.exhaust().requeue(delayed.nextAttemptAt()).sameWindowAs(sending));
    }

    @Test
    void missingRouteDoesNotConsumeMerchantAttempt() {
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusMinutes(1));
        nativeTasks.put(task.bizId(), task);
        when(transport.fingerprint(ArgumentMatchers.any())).thenThrow(new IllegalStateException());
        assertThrows(IllegalStateException.class, () -> invoke(task, service(NOW)));
        assertEquals(0, current.get().attemptCount());
        verify(tasks, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void routeFingerprintStaysFrozenAcrossLaterConfigurationChanges() {
        var first = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusMinutes(1));
        nativeTasks.put(first.bizId(), first);
        invoke(first, service(NOW));
        when(transport.fingerprint(ArgumentMatchers.any())).thenReturn(CHANGED_ROUTE);
        var due = current.get().nextAttemptAt();
        var second = runningTask("delivery:1", due, "native-1", 1, NOW.plusMinutes(1));
        nativeTasks.put(second.bizId(), second);

        Assertions.assertThrows(CommonException.class, () -> invoke(second, service(due.plusSeconds(1))));
        assertEquals(ROUTE, current.get().routeFingerprint());
        assertEquals(1, current.get().attemptCount());
        verify(transport).send(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void capsTransportBudgetToRemainingLeaseMinusCommitReserve() {
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plus(Duration.ofMillis(600)));
        nativeTasks.put(task.bizId(), task);
        var budget = ArgumentCaptor.forClass(Duration.class);

        invoke(task, service(NOW));

        verify(transport).send(ArgumentMatchers.any(), budget.capture());
        assertEquals(Duration.ofMillis(350), budget.getValue());
        assertEquals(MerchantNotificationState.PENDING, current.get().state());
    }

    @Test
    void shortLeasePreservesTheLastPermitForNativeRetry() {
        var original = delivery(policy(5, 1, 3600));
        current.set(original);
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plus(Duration.ofMillis(250)));
        nativeTasks.put(task.bizId(), task);
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> invoke(task, service(NOW)))
                        .getResultCode());
        assertSame(original, current.get());
        assertTrue(operations.isEmpty());
        assertEquals(1, manager.rollbacks);
        verify(transport, never()).fingerprint(ArgumentMatchers.any());
        verify(transport, never()).send(ArgumentMatchers.any(), ArgumentMatchers.any());

        var retry = runningTask("delivery:0", NOW.plusMinutes(1), "native-0", 2, NOW.plusMinutes(2));
        nativeTasks.put(retry.bizId(), retry);
        when(transport.send(ArgumentMatchers.any(), ArgumentMatchers.any())).thenReturn(true);
        invoke(retry, service(retry.nextExecuteAt()));
        assertEquals(1, current.get().attemptCount());
        assertEquals(MerchantNotificationState.ACKED, current.get().state());
        verify(transport).send(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void leaseLostWhileWaitingForDeliveryLockCannotAdvanceTheCursor() {
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusMinutes(1));
        nativeTasks.put(task.bizId(), task);
        assertThrows(
                IllegalStateException.class,
                () -> service(NOW).handle(task, () -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    throw new IllegalStateException("Task lease lost");
                }));
        verify(deliveries).lock("delivery");
        assertEquals(0, current.get().attemptCount());
        assertTrue(operations.isEmpty());
        verify(transport, never()).send(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void routeResolutionCannotSpendTheRemainingLeaseAndStillReserveAnAttempt() {
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusSeconds(1));
        nativeTasks.put(task.bizId(), task);
        var clock = mock(Clock.class);
        var zone = ZoneId.systemDefault();
        var start = NOW.atZone(zone).toInstant();
        when(clock.getZone()).thenReturn(zone);
        when(clock.instant()).thenReturn(start, start, start.plusMillis(800));
        var handler = new MerchantNotificationService(deliveries, transport, tasks, transactions, clock);
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> invoke(task, handler)).getResultCode());
        assertEquals(0, current.get().attemptCount());
        assertTrue(operations.isEmpty());
        verify(transport, never()).send(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void finalFailureClosesDeliveryWithoutWaitingForSuccessorAndCapsWindow() {
        current.set(delivery(policy(5, 1, 1)));
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusMinutes(1));
        nativeTasks.put(task.bizId(), task);
        invoke(task, service(NOW.plusNanos(800_000_000)));
        verify(transport).send(ArgumentMatchers.any(), eq(Duration.ofMillis(200)));
        assertEquals(MerchantNotificationState.EXHAUSTED, current.get().state());
        assertEquals(1, current.get().attemptCount());
    }

    @Test
    void leaseBudgetLostAfterCommitKeepsPermitAndSuccessorWithoutSending() {
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusSeconds(1));
        nativeTasks.put(task.bizId(), task);
        var clock = mock(Clock.class);
        var zone = ZoneId.systemDefault();
        var start = NOW.atZone(zone).toInstant();
        when(clock.getZone()).thenReturn(zone);
        when(clock.instant()).thenReturn(start, start, start, start.plusMillis(800));
        invoke(task, new MerchantNotificationService(deliveries, transport, tasks, transactions, clock));
        verify(transport, never()).send(ArgumentMatchers.any(), ArgumentMatchers.any());
        assertEquals(1, current.get().attemptCount());
        assertEquals(MerchantNotificationState.PENDING, current.get().state());
        verify(tasks)
                .submit(eq(TaskSubmission.scheduled(
                        MerchantNotificationService.TYPE,
                        "delivery:1",
                        current.get().nextAttemptAt())));
    }

    @Test
    void windowExpiringDuringPermitCommitPreventsTransport() {
        current.set(delivery(policy(5, 2, 1)));
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusMinutes(1));
        nativeTasks.put(task.bizId(), task);
        var clock = mock(Clock.class);
        var zone = ZoneId.systemDefault();
        var start = NOW.atZone(zone).toInstant();
        when(clock.getZone()).thenReturn(zone);
        when(clock.instant()).thenReturn(start, start, start, start.plusSeconds(1));
        invoke(task, new MerchantNotificationService(deliveries, transport, tasks, transactions, clock));
        verify(transport, never()).send(ArgumentMatchers.any(), ArgumentMatchers.any());
        assertEquals(MerchantNotificationState.EXHAUSTED, current.get().state());
    }

    @Test
    void requeuedRefundIgnoresPriorSuccessorAndUsesMonotonicTaskKeys() {
        var first = delivery(policy(5, 1, 3600), "RefundSucceeded").begin(NOW, ROUTE);
        var due = first.nextAttemptAt();
        var reset = first.exhaust().requeue(NOW);
        assertEquals(due, reset.nextAttemptAt());
        current.set(reset);
        var stale = runningTask("delivery:1", due, "old", 1, due.plusMinutes(1));
        nativeTasks.put(stale.bizId(), stale);
        invoke(stale, service(due));
        assertEquals(reset, current.get());
        assertTrue(operations.isEmpty());
        var active = runningTask("delivery:3", due, "new", 1, due.plusMinutes(1));
        nativeTasks.put(active.bizId(), active);
        when(transport.send(ArgumentMatchers.any(), ArgumentMatchers.any())).thenReturn(true);
        invoke(active, service(due));
        assertTrue(operations.contains("register:delivery:4"));
        assertEquals(MerchantNotificationState.ACKED, current.get().state());
        assertEquals(1, current.get().attemptCount());
    }

    @Test
    void lateAckCannotFinishARequeuedRefund() {
        current.set(delivery(policy(5, 1, 3600), "RefundFailed"));
        var task = runningTask("delivery:0", NOW, "old", 1, NOW.plusMinutes(1));
        nativeTasks.put(task.bizId(), task);
        when(transport.send(ArgumentMatchers.any(), ArgumentMatchers.any())).thenAnswer(call -> {
            var sending = current.get();
            var due = sending.nextAttemptAt();
            current.set(sending.exhaust().requeue(due).begin(due, ROUTE));
            return true;
        });
        invoke(task, service(NOW));
        assertEquals(MerchantNotificationState.PENDING, current.get().state());
        assertEquals(4, current.get().rowVersion());
    }

    @Test
    void priorFailureCannotExhaustANewerFinalAttempt() {
        current.set(delivery(policy(5, 2, 3600)));
        var task = runningTask("delivery:0", NOW, "native-0", 1, NOW.plusMinutes(1));
        nativeTasks.put(task.bizId(), task);
        when(transport.send(ArgumentMatchers.any(), ArgumentMatchers.any())).thenAnswer(call -> {
            var prior = current.get();
            current.set(prior.begin(prior.nextAttemptAt(), ROUTE));
            return false;
        });
        invoke(task, service(NOW));
        assertEquals(2, current.get().attemptCount());
        assertEquals(MerchantNotificationState.PENDING, current.get().state());
    }

    private MerchantNotificationService service(LocalDateTime now) {
        var clock = Clock.fixed(now.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        return new MerchantNotificationService(deliveries, transport, tasks, transactions, clock);
    }

    private void invoke(TaskExecution task, MerchantNotificationService service) {
        service.handle(task, () -> assertTrue(TransactionSynchronizationManager.isActualTransactionActive()));
    }
}
