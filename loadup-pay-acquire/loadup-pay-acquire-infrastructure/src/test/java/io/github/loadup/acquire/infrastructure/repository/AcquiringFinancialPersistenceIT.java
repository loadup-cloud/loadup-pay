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
package io.github.loadup.acquire.infrastructure.repository;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.REFUND_REQUIRES_FINAL_ORDER;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.acquire.infrastructure.repository.AcquiringPersistenceFixtures.AT;
import static io.github.loadup.acquire.infrastructure.repository.AcquiringPersistenceFixtures.OWNER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.converter.AcquireOrderConverter;
import io.github.loadup.acquire.app.converter.OrderSnapshotConverter;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.app.port.OrderSnapshotReader;
import io.github.loadup.acquire.app.port.PaymentAcceptanceClient;
import io.github.loadup.acquire.app.port.PaymentAcceptanceRequest;
import io.github.loadup.acquire.app.port.PaymentClosureClient;
import io.github.loadup.acquire.app.port.PaymentOutcomeClient;
import io.github.loadup.acquire.app.port.RefundBusinessStore;
import io.github.loadup.acquire.app.security.AcquireActor;
import io.github.loadup.acquire.app.security.AcquireActorProvider;
import io.github.loadup.acquire.app.security.AcquireServiceActor;
import io.github.loadup.acquire.app.security.AcquireServiceActorProvider;
import io.github.loadup.acquire.app.security.MerchantNotificationActor;
import io.github.loadup.acquire.app.security.MerchantNotificationActorProvider;
import io.github.loadup.acquire.app.service.AllocationRecoveryQueue;
import io.github.loadup.acquire.app.service.MerchantNotificationEvents;
import io.github.loadup.acquire.app.service.OrderCreationTransactions;
import io.github.loadup.acquire.app.service.OrderSnapshotEvents;
import io.github.loadup.acquire.app.service.PaymentInitiationOperations;
import io.github.loadup.acquire.app.service.PaymentInitiationService;
import io.github.loadup.acquire.app.service.PaymentOutcomeOperations;
import io.github.loadup.acquire.app.service.PaymentProgressService;
import io.github.loadup.acquire.app.service.RefundBusinessEvents;
import io.github.loadup.acquire.app.service.RefundBusinessService;
import io.github.loadup.acquire.client.command.AcquireRefundCommand;
import io.github.loadup.acquire.client.command.PaymentProgressRefreshCommand;
import io.github.loadup.acquire.client.command.PaymentStartCommand;
import io.github.loadup.acquire.client.dto.PaymentStartDTO;
import io.github.loadup.acquire.domain.gateway.MerchantNotificationGateway;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.PaymentOutcomeGateway;
import io.github.loadup.acquire.domain.model.AllocationState;
import io.github.loadup.acquire.domain.model.MerchantNotificationDelivery;
import io.github.loadup.acquire.domain.model.MerchantNotificationPolicy;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.acquire.infrastructure.codec.OrderCreationCodecImpl;
import io.github.loadup.acquire.infrastructure.codec.PaymentInitiationCodecImpl;
import io.github.loadup.acquire.infrastructure.converter.OrderCreationStorageConverter;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.components.testcontainers.annotation.ContainerType;
import io.github.loadup.components.testcontainers.annotation.EnableTestContainers;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.NoInteractionDTO;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentOutcomeDTO;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.testify.fixture.FixtureSession;
import io.github.loadup.testify.fixture.RowKey;
import io.github.loadup.testify.starter.TestifyTest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.PersistenceExceptionTranslationAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Real A2/A3, native tasks, fee and Outbox persistence. Only the cross-service payment response is
 * simulated.
 */
@TestifyTest(
        classes = AcquiringFinancialPersistenceIT.Application.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnableTestContainers(value = ContainerType.POSTGRESQL, reuse = false)
@ExtendWith(DatabaseResetExtension.class)
class AcquiringFinancialPersistenceIT {
    private final OrderCreationGateway orders;
    private final PaymentOutcomeGateway outcomes;
    private final OrderCreationCodec codec;
    private final AcquireOrderConverter converter;
    private final OrderCreationTransactions transactions;
    private final PaymentInitiationService starts;
    private final PaymentProgressService progress;
    private final RefundBusinessStore refundStore;
    private final RefundBusinessService refunds;
    private final JdbcTemplate jdbc;
    private final RemotePayment remote;

    @Autowired
    AcquiringFinancialPersistenceIT(
            OrderCreationGateway orders,
            PaymentOutcomeGateway outcomes,
            OrderCreationCodec codec,
            AcquireOrderConverter converter,
            OrderCreationTransactions transactions,
            PaymentInitiationService starts,
            PaymentProgressService progress,
            RefundBusinessStore refundStore,
            RefundBusinessService refunds,
            JdbcTemplate jdbc,
            RemotePayment remote) {
        this.orders = orders;
        this.outcomes = outcomes;
        this.codec = codec;
        this.converter = converter;
        this.transactions = transactions;
        this.starts = starts;
        this.progress = progress;
        this.refundStore = refundStore;
        this.refunds = refunds;
        this.jdbc = jdbc;
        this.remote = remote;
    }

    @Test
    void exhaustedRefundReopensWithItsFrozenRouteAndNewDeadline(@Autowired MerchantNotificationGateway notifications) {
        var start = LocalDateTime.of(2026, 12, 20, 10, 0);
        var initial = MerchantNotificationDelivery.init(
                "delivery",
                "event",
                "order",
                "merchant",
                "RefundSucceeded",
                "refund",
                1,
                "frozen",
                "a".repeat(64),
                new MerchantNotificationPolicy("target", "key", 1000, 5, BigDecimal.ONE, 60, 1, 3600),
                start,
                start);
        var pending = initial.begin(start, "b".repeat(64));
        var exhausted = pending.exhaust();
        transactions.writeLocal(() -> {
            notifications.insert(initial);
            notifications.update(initial, pending);
            notifications.update(pending, exhausted);
            return true;
        });
        var next = exhausted.requeueRefund(start.plusDays(1));
        transactions.writeLocal(() -> {
            var locked = notifications.lock(initial.id()).orElseThrow();
            assertEquals(exhausted, locked);
            notifications.update(locked, next);
            return true;
        });
        assertEquals(next, notifications.find(initial.id()).orElseThrow());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    @BeforeEach
    void resetFaults() {
        remote.failSnapshot.set(false);
        remote.failLimitRestore.set(false);
        clearInvocations(remote.acceptance, remote.outcomes);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ORDER", "DIRECT_PAY"})
    void originalCreationModesRebuildFromTheirOwnPayloadAndDigest(String mode) {
        var fixture = seed(mode);
        transactions.readSnapshot(() -> {
            var rebuilt = orders.findOrder(fixture.stored().order().id()).orElseThrow();
            assertEquals(fixture.stored(), rebuilt);
            return true;
        });
    }

    @Test
    void concurrentSameActionCreatesOneHoldOneAllocationOneWakeupAndOneOutboxSnapshot() throws Exception {
        var fixture = seed("ORDER");
        var command = startCommand(fixture, 2000L);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<PaymentStartDTO> call = () -> {
                ready.countDown();
                await(start);
                return starts.startPayment(command);
            };
            var first = workers.submit(call);
            var second = workers.submit(call);
            await(ready);
            start.countDown();
            assertEquals(
                    first.get(15, TimeUnit.SECONDS).paymentId(),
                    second.get(15, TimeUnit.SECONDS).paymentId());
        } finally {
            start.countDown();
        }
        transactions.readSnapshot(() -> {
            var order = current(fixture).order();
            assertEquals(2000L, order.paymentReservedMinor());
            assertEquals(1, order.reservedPaymentCount());
            assertEquals(1L, order.version());
            assertEquals(0L, order.paidAmountMinor());
            assertEquals(1L, allocationCount(fixture));
            assertEquals(1L, cursorCount(fixture));
            assertEquals(1L, nativeCount(fixture));
            assertEquals(1L, outboxCount(fixture));
            return true;
        });
    }

    @Test
    void a2FaultAfterRealOutboxPublishRollsBackHoldAllocationWakeupCursorAndOutbox() {
        var fixture = seed("ORDER");
        remote.failSnapshot.set(true);
        assertThrows(IllegalStateException.class, () -> starts.startPayment(startCommand(fixture, 2000L)));
        transactions.readSnapshot(() -> {
            assertEquals(AcquireOrderState.INIT, current(fixture).order().state());
            assertEquals(0L, current(fixture).order().paymentReservedMinor());
            assertEquals(0L, allocationCount(fixture));
            assertEquals(0L, cursorCount(fixture));
            assertEquals(0L, nativeCount(fixture));
            assertEquals(0L, outboxCount(fixture));
            return true;
        });
        verify(remote.acceptance, never()).accept(any());
    }

    @Test
    void a3OutboxFaultRollsBackMoneyReceiptFeeAndOutboxButKeepsRemoteSuccessRecoverable(FixtureSession db) {
        var fixture = seed("ORDER");
        String payment = starts.startPayment(startCommand(fixture, 10000L)).paymentId();
        remote.successful.add(payment);
        remote.failSnapshot.set(true);
        assertThrows(
                IllegalStateException.class,
                () -> progress.refresh(new PaymentProgressRefreshCommand(
                        fixture.stored().order().id(), payment)));
        transactions.readSnapshot(() -> {
            var order = current(fixture).order();
            assertEquals(AcquireOrderState.PENDING, order.state());
            assertEquals(0L, order.paidAmountMinor());
            assertEquals(10000L, order.paymentReservedMinor());
            assertEquals(
                    AllocationState.HELD,
                    outcomes.findPayment(order.id(), payment)
                            .orElseThrow()
                            .allocation()
                            .state());
            assertEquals(0L, receiptCount(fixture));
            assertEquals(
                    0L,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM acquire_payment_refund_capacity WHERE payment_id = ?",
                            Long.class,
                            payment));
            assertEquals("INIT", feeState(fixture));
            assertEquals(0L, adjustmentCount(fixture));
            assertEquals(1L, outboxCount(fixture));
            return true;
        });
        progress.refresh(
                new PaymentProgressRefreshCommand(fixture.stored().order().id(), payment));
        progress.refresh(
                new PaymentProgressRefreshCommand(fixture.stored().order().id(), payment));
        assertPaidOnce(fixture, payment, db);
    }

    @Test
    void concurrentSameTerminalFactAppliesMoneyReceiptFeeAndSnapshotOnlyOnce(FixtureSession db) throws Exception {
        var fixture = seed("ORDER");
        String payment = starts.startPayment(startCommand(fixture, 10000L)).paymentId();
        remote.successful.add(payment);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var query = new PaymentProgressRefreshCommand(fixture.stored().order().id(), payment);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<Boolean> call = () -> {
                ready.countDown();
                await(start);
                progress.refresh(query);
                return true;
            };
            var first = workers.submit(call);
            var second = workers.submit(call);
            await(ready);
            start.countDown();
            assertTrue(first.get(15, TimeUnit.SECONDS));
            assertTrue(second.get(15, TimeUnit.SECONDS));
        } finally {
            start.countDown();
        }
        assertPaidOnce(fixture, payment, db);
    }

    @Test
    void conflictingEvidenceAfterACommittedReceiptCannotChangeMoneyOrPublishAgain(FixtureSession db) {
        var fixture = seed("ORDER");
        String payment = starts.startPayment(startCommand(fixture, 10000L)).paymentId();
        remote.successful.add(payment);
        var query = new PaymentProgressRefreshCommand(fixture.stored().order().id(), payment);
        progress.refresh(query);
        remote.conflictingEvidence.add(payment);
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> progress.refresh(query))
                        .getResultCode());
        assertPaidOnce(fixture, payment, db);
    }

    @Test
    void refundTerminalRequiresBalancedAmountsAndEvidence() {
        var refund = seedRefund(seed("ORDER"), 3000L);
        for (var state : List.of("SUCCEEDED", "FAILED", "PARTIAL_SUCCEEDED")) {
            assertThrows(
                    DataIntegrityViolationException.class,
                    () -> jdbc.update(
                            "UPDATE acquire_refund_request SET state = ? WHERE id = ?",
                            state,
                            refund.request().refundRequestId()));
        }
        assertThrows(
                DataIntegrityViolationException.class,
                () -> jdbc.update(
                        "UPDATE acquire_refund_allocation_plan SET state = 'SUCCEEDED' WHERE id = ?",
                        refund.allocation().id()));
        assertEquals(1, jdbc.update("""
                        UPDATE acquire_refund_request SET state = 'PARTIAL_SUCCEEDED',
                            succeeded_minor = 1000, failed_minor = 2000, updated_at = ? WHERE id = ?
                        """, AT, refund.request().refundRequestId()));
    }

    @Test
    void refundUnknownKeepsReservationAndSuccessRestoresLimitOnceWithReplayAcks() {
        var fixture = seed("ORDER");
        var refund = seedRefund(fixture, 3000L);
        String allocationId = refund.allocation().id();
        String executionId = AcquiringPersistenceFixtures.id("refund-execution");
        var unknown = execution(refund, executionId, RefundState.UNKNOWN, 2L, null, null);

        assertEquals(allocationId, refunds.accept(unknown));
        assertRefundUnknown(fixture, refund, executionId);
        assertProjectionCounts(refund, 1, 0);

        var success =
                execution(refund, executionId, RefundState.SUCCEEDED, 3L, refund.evidenceId(), refund.succeededAt());
        remote.failLimitRestore.set(true);
        assertThrows(InjectedLimitRestoreException.class, () -> refunds.accept(success));
        assertRefundUnknown(fixture, refund, executionId);
        assertProjectionCounts(refund, 1, 0);

        // The fixture clock is fixed. Distinguish an actual write from the original insert.
        var earlier = AT.minusMinutes(1);
        jdbc.update(
                "UPDATE acquire_refund_request SET updated_at = ? WHERE id = ?",
                earlier,
                refund.request().refundRequestId());
        jdbc.update("UPDATE acquire_refund_allocation_plan SET updated_at = ? WHERE id = ?", earlier, allocationId);
        jdbc.update(
                "UPDATE acquire_payment_refund_capacity SET updated_at = ? WHERE payment_id = ?",
                earlier,
                refund.payment().paymentId());
        jdbc.update(
                "UPDATE acquire_order_refund_summary SET updated_at = ? WHERE order_id = ?",
                earlier,
                refund.request().orderId());
        assertEquals(allocationId, refunds.accept(success));
        assertEquals(1, jdbc.queryForObject("""
                        SELECT count(*) FROM acquire_refund_request r
                        JOIN acquire_refund_allocation_plan p ON p.refund_request_id = r.id
                        JOIN acquire_payment_refund_capacity c ON c.payment_id = p.payment_id
                        JOIN acquire_order_refund_summary s ON s.order_id = r.order_id
                        WHERE r.id = ? AND r.created_at = ? AND p.created_at = r.created_at
                            AND r.updated_at = ? AND p.updated_at = r.updated_at
                            AND c.updated_at = r.updated_at AND s.updated_at = r.updated_at
                        """, Integer.class, refund.request().refundRequestId(), AT, AT));
        assertRefundSucceeded(fixture, refund, executionId);
        assertProjectionCounts(refund, 2, 1);

        assertEquals(allocationId, refunds.accept(success));
        assertEquals(allocationId, refunds.accept(success));
        assertEquals(allocationId, refunds.accept(unknown));
        assertRefundSucceeded(fixture, refund, executionId);
        assertProjectionCounts(refund, 2, 1);
    }

    private void assertProjectionCounts(RefundSeed refund, long snapshots, long summaries) {
        assertEquals(
                snapshots,
                projectionCount(
                        RefundBusinessEvents.REQUEST_TASK, refund.request().refundRequestId()));
        assertEquals(
                snapshots,
                projectionCount(
                        RefundBusinessEvents.ALLOCATION_TASK,
                        refund.allocation().id()));
        assertEquals(
                summaries + 1, // Initial zero summary is published once per order.
                projectionCount(
                        RefundBusinessEvents.SUMMARY_TASK, refund.request().orderId()));
    }

    private long projectionCount(String type, String aggregateId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM loadup_task WHERE task_type = ? AND payload::jsonb ->> 'aggregateId' = ?
                    AND biz_id = payload::jsonb ->> 'deliveryId'
                """, Long.class, type, aggregateId);
    }

    @Test
    void unrelatedPaymentEvidenceRollsBackTheSuccessfulTransition() {
        var refund = seedRefund(seed("ORDER"), 3000L);
        var payment = refund.payment();
        String wrongEvidence = JsonUtil.toJson(payment).replace(payment.paymentId(), "unrelated-payment");
        assertEquals(1, jdbc.update("""
                UPDATE acquire_payment_refund_capacity SET payment_evidence = ?, updated_at = ?
                WHERE payment_id = ?
                """, wrongEvidence, AT, payment.paymentId()));
        var success = execution(
                refund,
                AcquiringPersistenceFixtures.id("execution"),
                RefundState.SUCCEEDED,
                3L,
                refund.evidenceId(),
                refund.succeededAt());

        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> refunds.accept(success))
                        .getResultCode());
        assertEquals(new RefundCapacityRow(10000L, 0L, 3000L, 1L), capacity(payment.paymentId()));
        assertEquals(new RefundSummaryRow(0L, 3000L, 1L), summary(payment.orderId()));
        assertEquals("INIT", allocation(refund.allocation().id()).state());
        assertEquals(
                refund.request(),
                refundStore.request(refund.request().refundRequestId()).snapshot());
        assertEquals(0L, limitTaskCount(refund.allocation().id()));
    }

    @Test
    void fullOnlyRefundWaitsForTheLastHeldPaymentAndUsesTheFinalCollectedAmount() {
        var fixture = seed(AcquiringPersistenceFixtures.order(codec, converter, "ORDER", false));
        var first = collect(fixture, 4000);
        var orderId = first.orderId();
        var refundNo = AcquiringPersistenceFixtures.id("merchant-refund");
        var premature = new AcquireRefundCommand(orderId, refundNo, 4000L, "RETURN", null);
        assertSame(
                REFUND_REQUIRES_FINAL_ORDER,
                assertThrows(CommonException.class, () -> refunds.create(premature))
                        .getResultCode());
        var second = starts.startPayment(startCommand(fixture, 6000L)).paymentId();
        assertEquals(6000L, current(fixture).order().paymentReservedMinor());
        assertSame(
                REFUND_REQUIRES_FINAL_ORDER,
                assertThrows(CommonException.class, () -> refunds.create(premature))
                        .getResultCode());
        assertEquals(0L, capacity(first.paymentId()).reserved());
        assertTrue(
                refundStore.byMerchantNumber(first.payeeMerchantId(), refundNo).isEmpty());

        remote.successful.add(second);
        progress.refresh(new PaymentProgressRefreshCommand(orderId, second));
        assertEquals(AcquireOrderState.PAID, current(fixture).order().state());
        var full = new AcquireRefundCommand(orderId, refundNo, 10000L, "RETURN", null);
        var accepted = refunds.create(full);
        assertEquals(accepted, refunds.create(full));
        assertEquals(4000L, capacity(first.paymentId()).reserved());
        assertEquals(6000L, capacity(second).reserved());
    }

    @Test
    void partialRefundPolicyStillAllowsRefundsWhileTheOrderIsOpen() {
        var fixture = seed("ORDER");
        var first = collect(fixture, 4000);
        assertEquals(AcquireOrderState.PENDING, current(fixture).order().state());
        refunds.create(new AcquireRefundCommand(
                first.orderId(), AcquiringPersistenceFixtures.id("merchant-refund"), 1000L, "RETURN", null));
        assertEquals(1000L, capacity(first.paymentId()).reserved());
    }

    @Test
    void missingFirstCollectionBlocksEvenASmallRefundUntilRefreshRestoresFifo() {
        var fixture = seed("ORDER");
        var left = collect(fixture, 4000);
        var right = collect(fixture, 6000);
        boolean leftFirst = left.paymentId().compareTo(right.paymentId()) < 0;
        var first = leftFirst ? left : right;
        var second = leftFirst ? right : left;
        var command = new AcquireRefundCommand(
                first.orderId(), AcquiringPersistenceFixtures.id("merchant-refund"), 1000L, "RETURN", null);
        assertEquals(
                1, jdbc.update("DELETE FROM acquire_payment_refund_capacity WHERE payment_id = ?", first.paymentId()));
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> refunds.create(command))
                        .getResultCode());
        assertEquals(0L, capacity(second.paymentId()).reserved());
        var refresh = new PaymentProgressRefreshCommand(first.orderId(), first.paymentId());
        progress.refresh(refresh);
        var request = refunds.create(command);
        assertEquals(1000L, refundPart(fixture, request, first).allocation().amountMinor());
        progress.refresh(refresh);
        assertEquals(1000L, capacity(first.paymentId()).reserved());
        assertEquals(0L, capacity(second.paymentId()).reserved());
    }

    @Test
    void replayMustNotRecreateUnusedCapacityWhenRefundHistoryExists() {
        var refund = seedRefund(seed("ORDER"), 3000L);
        var payment = refund.payment();
        assertEquals(
                1,
                jdbc.update("DELETE FROM acquire_payment_refund_capacity WHERE payment_id = ?", payment.paymentId()));
        var refresh = new PaymentProgressRefreshCommand(payment.orderId(), payment.paymentId());
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> progress.refresh(refresh))
                        .getResultCode());
        assertEquals(
                0L,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM acquire_payment_refund_capacity WHERE payment_id = ?",
                        Long.class,
                        payment.paymentId()));
    }

    @Test
    void splitRefundKeepsIndependentBalancesAndConvergesToPartialSuccess() {
        var fixture = seed("ORDER");
        var left = collect(fixture, 4000);
        var right = collect(fixture, 6000);
        boolean leftFirst = left.paymentId().compareTo(right.paymentId()) < 0;
        var first = leftFirst ? left : right;
        var second = leftFirst ? right : left;
        var request = refunds.create(new AcquireRefundCommand(
                first.orderId(), AcquiringPersistenceFixtures.id("merchant-refund"), 10000L, "RETURN", null));
        var successful = refundPart(fixture, request, first);
        var rejected = refundPart(fixture, request, second);
        assertProjectionCounts(successful, 1, 1);
        assertEquals(
                1L,
                projectionCount(
                        RefundBusinessEvents.ALLOCATION_TASK,
                        rejected.allocation().id()));
        String firstId = AcquiringPersistenceFixtures.id("execution");
        String secondId = AcquiringPersistenceFixtures.id("execution");
        var unknown = execution(successful, firstId, RefundState.UNKNOWN, 2, null, null);
        refunds.accept(unknown);
        var waiting = execution(rejected, secondId, RefundState.UNKNOWN, 2, null, null);
        assertEquals(1L, dispatchCount(successful));
        assertEquals(0L, dispatchCount(rejected));
        assertThrows(CommonException.class, () -> refunds.accept(waiting));
        String id = request.refundRequestId();
        assertEquals(1, refundStore.request(id).snapshot().unknownCount());

        var success = execution(
                successful, firstId, RefundState.SUCCEEDED, 3, successful.evidenceId(), successful.succeededAt());
        refunds.accept(success);
        refunds.accept(success);
        refunds.accept(unknown);
        assertEquals(1L, dispatchCount(rejected));
        refunds.accept(waiting);
        var partial = refundStore.request(id).snapshot();
        assertEquals("PROCESSING", partial.state());
        assertEquals(first.amountMinor(), partial.succeededMinor());
        assertEquals(1, partial.unknownCount());
        assertEquals(3L, partial.sourceVersion());
        assertEquals(second.amountMinor(), capacity(second.paymentId()).reserved());

        var failure = execution(rejected, secondId, RefundState.FAILED, 3, rejected.evidenceId(), null);
        refunds.accept(failure);
        refunds.accept(failure);
        var completed = refundStore.request(id).snapshot();
        assertEquals("PARTIAL_SUCCEEDED", completed.state());
        assertEquals(first.amountMinor(), completed.succeededMinor());
        assertEquals(second.amountMinor(), completed.failedMinor());
        assertEquals(0, completed.unknownCount());
        assertEquals(4L, completed.sourceVersion());
        assertEquals(new RefundSummaryRow(first.amountMinor(), 0L, 3L), summary(first.orderId()));
        assertEquals(
                new RefundCapacityRow(first.amountMinor(), first.amountMinor(), 0L, 2L), capacity(first.paymentId()));
        assertEquals(new RefundCapacityRow(second.amountMinor(), 0L, 0L, 2L), capacity(second.paymentId()));
        assertEquals(0L, limitTaskCount(rejected.allocation().id()));
        assertEquals(1L, limitTaskCount(successful.allocation().id()));
        var evidence =
                JsonUtil.fromJson(limitTaskPayload(successful.allocation().id()), RefundFinancialEvidence.class);
        assertEquals(first, evidence.payment());
        assertEquals(first.amountMinor(), evidence.cumulativePaymentRefundedMinor());
        assertEquals(2L, evidence.paymentRefundVersion());

        var retry = new AcquireRefundCommand(
                first.orderId(), AcquiringPersistenceFixtures.id("retry"), second.amountMinor(), "RETURN", id);
        var compensation = refunds.create(retry);
        assertEquals(compensation, refunds.create(retry));
        assertEquals(id, refundStore.request(compensation.refundRequestId()).compensatesRequestId());
        assertEquals(1L, dispatchCount(refundPart(fixture, compensation, second)));
        assertEquals(second.amountMinor(), capacity(second.paymentId()).reserved());
        assertEquals(completed, refundStore.request(id).snapshot());
    }

    private long dispatchCount(RefundSeed part) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM loadup_task WHERE task_type = ? AND biz_id = ?",
                Long.class,
                RefundBusinessService.DISPATCH_TASK,
                part.allocation().id());
    }

    private RefundSeed refundPart(
            AcquiringPersistenceFixtures.Fixture fixture,
            RefundRequestSnapshotDTO request,
            PaymentFinancialEvidence payment) {
        String id = jdbc.queryForObject(
                "SELECT id FROM acquire_refund_allocation_plan WHERE refund_request_id = ? AND payment_id = ?",
                String.class,
                request.refundRequestId(),
                payment.paymentId());
        return new RefundSeed(
                fixture,
                payment,
                request,
                refundStore.allocation(id),
                AcquiringPersistenceFixtures.id("refund-evidence"),
                BusinessTime.external(AT));
    }

    @Test
    void failedRefundReleasesReservationWithoutRefundingOrLimitTask() {
        var fixture = seed("ORDER");
        var refund = seedRefund(fixture, 3000L);
        String orderId = fixture.stored().order().id();
        String paymentId = refund.payment().paymentId();
        String allocationId = refund.allocation().id();
        var failed = execution(
                refund,
                AcquiringPersistenceFixtures.id("refund-execution"),
                RefundState.FAILED,
                2L,
                refund.evidenceId(),
                null);

        assertEquals(allocationId, refunds.accept(failed));

        transactions.readSnapshot(() -> {
            var capacity = capacity(paymentId);
            assertEquals(0L, capacity.refunded());
            assertEquals(0L, capacity.reserved());
            assertEquals(2L, capacity.version());
            assertEquals(10000L, capacity.available());
            var summary = summary(orderId);
            assertEquals(0L, summary.refunded());
            assertEquals(0L, summary.reserved());
            assertEquals(2L, summary.version());
            var allocation = allocation(allocationId);
            assertEquals("FAILED", allocation.state());
            assertEquals(1L, allocation.version());
            assertEquals(2L, allocation.executionVersion());
            assertEquals(refund.evidenceId(), allocation.evidenceId());
            var request =
                    refundStore.request(refund.request().refundRequestId()).snapshot();
            assertEquals("FAILED", request.state());
            assertEquals(0L, request.succeededMinor());
            assertEquals(3000L, request.failedMinor());
            assertEquals(0, request.unknownCount());
            assertEquals(1L, request.sourceVersion());
            var fee = fee(orderId);
            assertEquals("CONFIRMED", fee.state());
            assertEquals(0L, fee.basisVersion());
            assertEquals(0L, fee.basisMinor());
            assertEquals(0L, limitTaskCount(allocationId));
            return true;
        });
    }

    private void assertRefundUnknown(
            AcquiringPersistenceFixtures.Fixture fixture, RefundSeed refund, String executionId) {
        String orderId = fixture.stored().order().id();
        String paymentId = refund.payment().paymentId();
        String allocationId = refund.allocation().id();
        transactions.readSnapshot(() -> {
            var capacity = capacity(paymentId);
            assertEquals(0L, capacity.refunded());
            assertEquals(3000L, capacity.reserved());
            assertEquals(1L, capacity.version());
            var summary = summary(orderId);
            assertEquals(0L, summary.refunded());
            assertEquals(3000L, summary.reserved());
            assertEquals(1L, summary.version());
            var allocation = allocation(allocationId);
            assertEquals("UNKNOWN", allocation.state());
            assertEquals(1L, allocation.version());
            assertEquals(2L, allocation.executionVersion());
            assertEquals(executionId, allocation.executionId());
            var request =
                    refundStore.request(refund.request().refundRequestId()).snapshot();
            assertEquals("PROCESSING", request.state());
            assertEquals(1, request.unknownCount());
            assertEquals(1L, request.sourceVersion());
            var fee = fee(orderId);
            assertEquals("CONFIRMED", fee.state());
            assertEquals(0L, fee.basisVersion());
            assertEquals(0L, fee.basisMinor());
            assertEquals(0L, limitTaskCount(allocationId));
            return true;
        });
    }

    private void assertRefundSucceeded(
            AcquiringPersistenceFixtures.Fixture fixture, RefundSeed refund, String executionId) {
        String orderId = fixture.stored().order().id();
        String paymentId = refund.payment().paymentId();
        String allocationId = refund.allocation().id();
        transactions.readSnapshot(() -> {
            var capacity = capacity(paymentId);
            assertEquals(3000L, capacity.refunded());
            assertEquals(0L, capacity.reserved());
            assertEquals(2L, capacity.version());
            assertEquals(7000L, capacity.available());
            var summary = summary(orderId);
            assertEquals(3000L, summary.refunded());
            assertEquals(0L, summary.reserved());
            assertEquals(2L, summary.version());
            var allocation = allocation(allocationId);
            assertEquals("SUCCEEDED", allocation.state());
            assertEquals(2L, allocation.version());
            assertEquals(3L, allocation.executionVersion());
            assertEquals(executionId, allocation.executionId());
            assertEquals(refund.evidenceId(), allocation.evidenceId());
            var request =
                    refundStore.request(refund.request().refundRequestId()).snapshot();
            assertEquals("SUCCEEDED", request.state());
            assertEquals(3000L, request.succeededMinor());
            assertEquals(0L, request.failedMinor());
            assertEquals(0, request.unknownCount());
            assertEquals(2L, request.sourceVersion());
            var fee = fee(orderId);
            assertEquals("CONFIRMED", fee.state());
            assertEquals(2L, fee.basisVersion());
            assertEquals(3000L, fee.basisMinor());
            assertEquals(1L, limitTaskCount(allocationId));
            var evidence = JsonUtil.fromJson(limitTaskPayload(allocationId), RefundFinancialEvidence.class);
            assertEquals(1, evidence.schemaVersion());
            assertEquals(allocationId, evidence.refundId());
            assertEquals(refund.request().refundRequestId(), evidence.refundRequestId());
            assertEquals(2L, evidence.refundVersion());
            assertEquals(refund.evidenceId(), evidence.refundEvidenceId());
            assertEquals(3000L, evidence.amountMinor());
            assertEquals(3000L, evidence.cumulativePaymentRefundedMinor());
            assertEquals(2L, evidence.paymentRefundVersion());
            assertEquals(refund.succeededAt(), evidence.refundedAt());
            assertEquals(refund.payment(), evidence.payment());
            return true;
        });
    }

    private PaymentFinancialEvidence collect(AcquiringPersistenceFixtures.Fixture fixture, long amount) {
        String orderId = fixture.stored().order().id();
        var start = new PaymentStartCommand(
                orderId,
                AcquiringPersistenceFixtures.id("action"),
                amount,
                new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5),
                new NoInteractionDTO());
        String paymentId = starts.startPayment(start).paymentId();
        remote.successful.add(paymentId);
        progress.refresh(new PaymentProgressRefreshCommand(orderId, paymentId));
        var command = remote.commands.get(paymentId);
        assertNotNull(command);
        return new PaymentFinancialEvidence(
                1,
                paymentId,
                orderId,
                command.allocationId(),
                command.paymentId(),
                command.payeeMerchantId(),
                command.amountMinor(),
                command.currency(),
                PaymentState.SUCCEEDED,
                3L,
                "original-proof",
                "remote-attempt",
                BusinessTime.external(AT),
                BusinessTime.external(AT),
                false);
    }

    private RefundSeed seedRefund(AcquiringPersistenceFixtures.Fixture fixture, long refundMinor) {
        var payment = collect(fixture, 10000L);
        String orderId = payment.orderId();
        String paymentId = payment.paymentId();
        var createdAt = BusinessTime.external(AT);
        String requestId = AcquiringPersistenceFixtures.id("refund-request");
        String allocationId = AcquiringPersistenceFixtures.id("refund-allocation");
        var snapshot = new RefundRequestSnapshotDTO(
                requestId,
                orderId,
                payment.payeeMerchantId(),
                AcquiringPersistenceFixtures.id("merchant-refund"),
                refundMinor,
                "CNY",
                "INIT",
                0,
                0,
                0,
                createdAt,
                0);
        var allocation = new RefundBusinessStore.Allocation(
                allocationId, requestId, paymentId, refundMinor, RefundState.INIT, 0, null, -1, null, createdAt, null);
        transactions.writeLocal(() -> {
            refundStore.insert(
                    new RefundBusinessStore.Request(
                            snapshot, "RETURN", "synthetic-merchant-applicant", "d".repeat(64), null),
                    List.of(allocation));
            return true;
        });
        return new RefundSeed(
                fixture,
                payment,
                snapshot,
                allocation,
                AcquiringPersistenceFixtures.id("refund-evidence"),
                BusinessTime.external(AT));
    }

    private ChannelRefundExecutionDTO execution(
            RefundSeed refund,
            String executionId,
            RefundState state,
            long version,
            String evidenceId,
            OffsetDateTime succeededAt) {
        return new ChannelRefundExecutionDTO(
                executionId,
                refund.allocation().id(),
                refund.request().refundRequestId(),
                refund.fixture().stored().order().id(),
                refund.payment().paymentId(),
                refund.request().payeeMerchantId(),
                refund.allocation().amountMinor(),
                refund.request().currency(),
                state,
                version,
                evidenceId,
                succeededAt);
    }

    private RefundCapacityRow capacity(String paymentId) {
        return Objects.requireNonNull(jdbc.queryForObject(
                """
                SELECT payment_amount_minor, refunded_minor, reserved_minor, row_version
                FROM acquire_payment_refund_capacity WHERE payment_id = ?
                """,
                (row, n) -> new RefundCapacityRow(
                        row.getLong("payment_amount_minor"),
                        row.getLong("refunded_minor"),
                        row.getLong("reserved_minor"),
                        row.getLong("row_version")),
                paymentId));
    }

    private RefundSummaryRow summary(String orderId) {
        return Objects.requireNonNull(jdbc.queryForObject(
                """
                SELECT refunded_minor, reserved_minor, row_version
                FROM acquire_order_refund_summary WHERE order_id = ?
                """,
                (row, n) -> new RefundSummaryRow(
                        row.getLong("refunded_minor"), row.getLong("reserved_minor"), row.getLong("row_version")),
                orderId));
    }

    private RefundAllocationRow allocation(String allocationId) {
        return Objects.requireNonNull(jdbc.queryForObject(
                """
                SELECT state, row_version, execution_version, execution_id, evidence_id
                FROM acquire_refund_allocation_plan WHERE id = ?
                """,
                (row, n) -> new RefundAllocationRow(
                        row.getString("state"),
                        row.getLong("row_version"),
                        row.getLong("execution_version"),
                        row.getString("execution_id"),
                        row.getString("evidence_id")),
                allocationId));
    }

    private FeeRow fee(String orderId) {
        return Objects.requireNonNull(jdbc.queryForObject(
                """
                SELECT state, refund_basis_version, refund_basis_minor
                FROM acquire_order_fee WHERE order_id = ?
                """,
                (row, n) -> new FeeRow(
                        row.getString("state"), row.getLong("refund_basis_version"), row.getLong("refund_basis_minor")),
                orderId));
    }

    private long limitTaskCount(String bizId) {
        return Objects.requireNonNull(jdbc.queryForObject(
                "SELECT COUNT(*) FROM loadup_task WHERE task_type = ? AND biz_id = ?",
                Long.class,
                RefundBusinessEvents.LIMIT_TASK,
                bizId));
    }

    private String limitTaskPayload(String bizId) {
        return Objects.requireNonNull(jdbc.queryForObject(
                "SELECT payload FROM loadup_task WHERE task_type = ? AND biz_id = ?",
                String.class,
                RefundBusinessEvents.LIMIT_TASK,
                bizId));
    }

    private AcquiringPersistenceFixtures.Fixture seed(String mode) {
        return seed(AcquiringPersistenceFixtures.order(codec, converter, mode));
    }

    private AcquiringPersistenceFixtures.Fixture seed(AcquiringPersistenceFixtures.Fixture fixture) {
        transactions.writeLocal(() -> {
            orders.insertIntent(fixture.intent());
            orders.insertOrder(fixture.stored(), fixture.fee(), fixture.feePayload());
            orders.updateIntent(
                    fixture.intent()
                            .finish(
                                    "COMPLETED",
                                    fixture.admission().admissionId(),
                                    BusinessTime.local(fixture.admission().materializeBefore()),
                                    "SUCCESS"),
                    0L);
            return true;
        });
        remote.merchant.set(fixture.stored().order().payeeMerchantId());
        remote.actor.set(new AcquireActor(OWNER, Set.of("pay:acquire:payment:start", "pay:acquire:payment:refresh")));
        return fixture;
    }

    private PaymentStartCommand startCommand(AcquiringPersistenceFixtures.Fixture fixture, long minor) {
        return new PaymentStartCommand(
                fixture.stored().order().id(),
                "original-action",
                minor,
                new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5),
                new NoInteractionDTO());
    }

    private StoredAcquireOrder current(AcquiringPersistenceFixtures.Fixture fixture) {
        return orders.findOrder(fixture.stored().order().id()).orElseThrow();
    }

    private void assertPaidOnce(AcquiringPersistenceFixtures.Fixture fixture, String payment, FixtureSession db) {
        transactions.readSnapshot(() -> {
            var order = current(fixture).order();
            assertEquals(AcquireOrderState.PAID, order.state());
            assertEquals(10000L, order.paidAmountMinor());
            assertEquals(0L, order.paymentReservedMinor());
            assertEquals(1, order.successfulPaymentCount());
            assertEquals(0, order.reservedPaymentCount());
            assertEquals(2L, order.version());
            assertEquals(
                    AllocationState.CONSUMED,
                    outcomes.findPayment(order.id(), payment)
                            .orElseThrow()
                            .allocation()
                            .state());
            assertEquals(1L, receiptCount(fixture));
            assertEquals(new RefundCapacityRow(10000L, 0L, 0L, 0L), capacity(payment));
            assertEquals("CONFIRMED", feeState(fixture));
            // A non-refundable fee has no refund-driven adjustment to book at confirmation.
            assertEquals(0L, adjustmentCount(fixture));
            assertEquals(2L, outboxCount(fixture));
            return true;
        });
        var orderKey = RowKey.of("acquire_order", "id", fixture.stored().order().id());
        var rows = db.assertNow();
        rows.expect(orderKey, "paid_amount_minor", 10000L);
        rows.expect(orderKey, "payment_reserved_minor", 0L);
        rows.expect(orderKey, "state", "PAID");
    }

    private long allocationCount(AcquiringPersistenceFixtures.Fixture f) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM acquire_order_payment_allocation WHERE order_id = ?",
                Long.class,
                f.stored().order().id());
    }

    private long receiptCount(AcquiringPersistenceFixtures.Fixture f) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM acquire_order_payment_outcome WHERE order_id = ?",
                Long.class,
                f.stored().order().id());
    }

    private long cursorCount(AcquiringPersistenceFixtures.Fixture f) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM acquire_allocation_recovery_cursor WHERE order_id = ?",
                Long.class,
                f.stored().order().id());
    }

    private long nativeCount(AcquiringPersistenceFixtures.Fixture f) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM loadup_task WHERE payload IS NULL", Long.class);
    }

    private long outboxCount(AcquiringPersistenceFixtures.Fixture f) {
        return Objects.requireNonNull(jdbc.queryForObject(
                "SELECT COUNT(*) FROM loadup_task WHERE payload IS NOT NULL AND payload::jsonb ->> 'aggregateId' = ?"
                        + " AND task_type = ?",
                Long.class,
                f.stored().order().id(),
                OrderSnapshotEvents.DELIVERY_TYPE));
    }

    private String feeState(AcquiringPersistenceFixtures.Fixture f) {
        return jdbc.queryForObject(
                "SELECT state FROM acquire_order_fee WHERE order_id = ?",
                String.class,
                f.stored().order().id());
    }

    private long adjustmentCount(AcquiringPersistenceFixtures.Fixture f) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM acquire_fee_adjustment WHERE order_id = ?",
                Long.class,
                f.stored().order().id());
    }

    private record RefundSeed(
            AcquiringPersistenceFixtures.Fixture fixture,
            PaymentFinancialEvidence payment,
            RefundRequestSnapshotDTO request,
            RefundBusinessStore.Allocation allocation,
            String evidenceId,
            OffsetDateTime succeededAt) {}

    private record RefundCapacityRow(long paymentAmount, long refunded, long reserved, long version) {
        long available() {
            return paymentAmount - refunded - reserved;
        }
    }

    private record RefundSummaryRow(long refunded, long reserved, long version) {}

    private record RefundAllocationRow(
            String state, long version, long executionVersion, String executionId, String evidenceId) {}

    private record FeeRow(String state, long basisVersion, long basisMinor) {}

    static class RemotePayment {
        final AtomicReference<AcquireActor> actor = new AtomicReference<>();
        final AtomicReference<String> merchant = new AtomicReference<>("synthetic-merchant");
        final AtomicBoolean failSnapshot = new AtomicBoolean();
        final AtomicBoolean failLimitRestore = new AtomicBoolean();
        final Map<String, PaymentAcceptanceRequest> commands = new ConcurrentHashMap<>();
        final Set<String> successful = ConcurrentHashMap.newKeySet();
        final Set<String> conflictingEvidence = ConcurrentHashMap.newKeySet();
        final PaymentAcceptanceClient acceptance = mock(PaymentAcceptanceClient.class);
        final PaymentClosureClient closure = mock(PaymentClosureClient.class);
        final PaymentOutcomeClient outcomes = mock(PaymentOutcomeClient.class);

        RemotePayment() {
            when(acceptance.accept(any())).thenAnswer(c -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                PaymentAcceptanceRequest command = c.getArgument(0);
                String key = command.paymentId();
                commands.compute(key, (ignored, old) -> {
                    if (old != null) {
                        assertEquals(old, command);
                    }
                    return command;
                });
                return response(command, false);
            });
            when(outcomes.outcome(anyString())).thenAnswer(c -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                PaymentAcceptanceRequest command = commands.get(c.getArgument(0));
                assertNotNull(command);
                boolean paid = successful.contains(command.paymentId());
                return new PaymentOutcomeDTO(
                        response(command, paid),
                        false,
                        command.paymentId(),
                        command.payeeMerchantId(),
                        paid ? BusinessTime.external(AT) : null);
            });
        }

        PaymentExecutionDTO response(PaymentAcceptanceRequest c, boolean succeeded) {
            String evidence = succeeded
                    ? (conflictingEvidence.contains(c.paymentId()) ? "conflicting-proof" : "original-proof")
                    : null;
            return new PaymentExecutionDTO(
                    c.paymentId(),
                    c.orderId(),
                    c.allocationId(),
                    c.amountMinor(),
                    c.currency(),
                    succeeded ? PaymentState.SUCCEEDED : PaymentState.INIT,
                    succeeded ? "remote-attempt" : null,
                    null,
                    evidence,
                    succeeded ? 3L : 0L,
                    BusinessTime.external(AT));
        }
    }

    static class FaultingSnapshotEvents extends OrderSnapshotEvents {
        private final RemotePayment remote;

        FaultingSnapshotEvents(
                OrderSnapshotReader reader,
                OrderSnapshotConverter converter,
                TaskTemplate outbox,
                IdGenerator ids,
                MerchantNotificationEvents notifications,
                RemotePayment remote) {
            super(reader, converter, outbox, ids, notifications);
            this.remote = remote;
        }

        public void publish(String orderId, long expectedVersion) {
            super.publish(orderId, expectedVersion);
            if (remote.failSnapshot.getAndSet(false)) {
                throw new IllegalStateException("Injected after real snapshot Outbox publication");
            }
        }
    }

    static class FaultingRefundEvents extends RefundBusinessEvents {
        private final RemotePayment remote;

        FaultingRefundEvents(TaskTemplate tasks, IdGenerator ids, Clock clock, RemotePayment remote) {
            super(tasks, ids, clock);
            this.remote = remote;
        }

        @Override
        public void restoreLimit(RefundFinancialEvidence evidence) {
            super.restoreLimit(evidence);
            if (remote.failLimitRestore.getAndSet(false)) {
                throw new InjectedLimitRestoreException("Injected after real limit restore task");
            }
        }
    }

    static class InjectedLimitRestoreException extends RuntimeException {
        InjectedLimitRestoreException(String message) {
            super(message);
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = PersistenceExceptionTranslationAutoConfiguration.class)
    @ComponentScan(basePackageClasses = {OrderCreationStorageConverter.class, AcquireOrderConverter.class})
    @Import({
        OrderCreationGatewayImpl.class,
        PaymentInitiationGatewayImpl.class,
        PaymentOutcomeGatewayImpl.class,
        AllocationRecoveryGatewayImpl.class,
        OrderSnapshotReaderImpl.class,
        OrderFeeGatewayImpl.class,
        MerchantNotificationGatewayImpl.class,
        RefundBusinessStoreImpl.class,
        OrderCreationCodecImpl.class,
        PaymentInitiationCodecImpl.class,
        OrderCreationTransactions.class,
        AllocationRecoveryQueue.class,
        PaymentInitiationOperations.class,
        PaymentInitiationService.class,
        PaymentOutcomeOperations.class,
        PaymentProgressService.class,
        MerchantNotificationEvents.class,
        RefundBusinessService.class
    })
    static class Application {
        @Bean("acquireClock")
        Clock acquireClock() {
            return Clock.fixed(AT.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        }

        @Bean
        RemotePayment remotePayment() {
            return new RemotePayment();
        }

        @Bean
        AcquireActorProvider actorProvider(RemotePayment remote) {
            return remote.actor::get;
        }

        @Bean
        AcquireServiceActorProvider serviceActorProvider() {
            return () -> new AcquireServiceActor("payment", Set.of(RefundBusinessService.OUTCOME_SCOPE));
        }

        @Bean
        MerchantNotificationActorProvider merchantNotificationActorProvider(RemotePayment remote) {
            return () -> new MerchantNotificationActor(
                    "MERCHANT_APP",
                    "synthetic-merchant-app",
                    remote.merchant.get(),
                    Set.of(RefundBusinessService.CREATE_SCOPE));
        }

        @Bean
        PaymentAcceptanceClient acceptance(RemotePayment remote) {
            return remote.acceptance;
        }

        @Bean
        PaymentClosureClient closure(RemotePayment remote) {
            return remote.closure;
        }

        @Bean
        PaymentOutcomeClient outcomes(RemotePayment remote) {
            return remote.outcomes;
        }

        @Bean
        OrderSnapshotEvents snapshotEvents(
                OrderSnapshotReader reader,
                OrderSnapshotConverter converter,
                TaskTemplate outbox,
                IdGenerator ids,
                MerchantNotificationEvents notifications,
                RemotePayment remote) {
            return new FaultingSnapshotEvents(reader, converter, outbox, ids, notifications, remote);
        }

        @Bean
        RefundBusinessEvents refundBusinessEvents(
                TaskTemplate tasks, IdGenerator ids, Clock clock, RemotePayment remote) {
            return new FaultingRefundEvents(tasks, ids, clock, remote);
        }
    }
}
