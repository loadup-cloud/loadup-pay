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
package io.github.loadup.payment.infrastructure.repository;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.payment.infrastructure.repository.FinancialPersistenceFixtures.AT;
import static io.github.loadup.payment.infrastructure.repository.FinancialPersistenceFixtures.id;
import static io.github.loadup.payment.infrastructure.repository.PaymentResultPersistenceIT.expireClaim;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.task.JdbcTaskRepository;
import io.github.loadup.components.task.TaskProperties;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.components.testcontainers.annotation.ContainerType;
import io.github.loadup.components.testcontainers.annotation.EnableTestContainers;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.converter.RefundProjectionConverter;
import io.github.loadup.payment.app.converter.RefundSettlementConverter;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.app.dispatch.PaymentFactRoutes;
import io.github.loadup.payment.app.model.RecoveryInventoryCell;
import io.github.loadup.payment.app.model.UnknownRecoveryWindow;
import io.github.loadup.payment.app.port.ChannelBindingCodec;
import io.github.loadup.payment.app.port.FailedRecoveryTaskReader;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.app.port.PaymentCaptureReader;
import io.github.loadup.payment.app.port.RecoveryInventoryReader;
import io.github.loadup.payment.app.port.RefundSnapshotReader;
import io.github.loadup.payment.app.port.UnknownRecoveryReader;
import io.github.loadup.payment.app.service.PaymentAcceptanceTransactions;
import io.github.loadup.payment.app.service.PaymentRecoveryService;
import io.github.loadup.payment.app.service.PaymentResultService;
import io.github.loadup.payment.app.service.RefundExecutionLocks;
import io.github.loadup.payment.app.service.RefundExecutionService;
import io.github.loadup.payment.app.service.RefundFinancialEvidenceVerifier;
import io.github.loadup.payment.app.service.RefundProjectionEvents;
import io.github.loadup.payment.app.service.RefundRecoveryService;
import io.github.loadup.payment.app.service.RefundResultService;
import io.github.loadup.payment.client.enums.PaymentCaptureBlocker;
import io.github.loadup.payment.client.enums.PaymentLedgerStatus;
import io.github.loadup.payment.client.enums.PaymentRecoveryKind;
import io.github.loadup.payment.client.enums.RefundRequestState;
import io.github.loadup.payment.domain.gateway.ChannelBindingManagementGateway;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentAttemptGateway;
import io.github.loadup.payment.domain.gateway.PaymentResultGateway;
import io.github.loadup.payment.domain.gateway.RefundGateway;
import io.github.loadup.payment.domain.gateway.RefundRecoveryGateway;
import io.github.loadup.payment.domain.gateway.RefundResultGateway;
import io.github.loadup.payment.domain.gateway.RefundSummaryGateway;
import io.github.loadup.payment.domain.model.PaymentCaptureRead;
import io.github.loadup.payment.domain.model.PaymentCaptureScope;
import io.github.loadup.payment.domain.model.PaymentExecutionGate;
import io.github.loadup.payment.domain.model.RefundAcceptanceEvidence;
import io.github.loadup.payment.domain.model.RefundCapacityReservation;
import io.github.loadup.payment.domain.model.RefundChannelReceipt;
import io.github.loadup.payment.domain.model.RefundOrder;
import io.github.loadup.payment.domain.model.RefundProgressChange;
import io.github.loadup.payment.domain.model.RefundReceiptDisposition;
import io.github.loadup.payment.domain.model.RefundRecoveryKey;
import io.github.loadup.payment.domain.model.RefundRequest;
import io.github.loadup.payment.domain.model.RefundTransactionClaim;
import io.github.loadup.payment.domain.model.RiskDecision;
import io.github.loadup.payment.domain.model.StoredPaymentGate;
import io.github.loadup.payment.domain.model.StoredRefundChild;
import io.github.loadup.payment.domain.model.StoredRefundRequest;
import io.github.loadup.payment.domain.policy.FifoRefundPolicy;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import io.github.loadup.payment.execution.model.RefundObservation;
import io.github.loadup.payment.infrastructure.codec.RefundResultCodecImpl;
import io.github.loadup.payment.infrastructure.converter.RefundAcceptanceStorageConverter;
import io.github.loadup.payment.infrastructure.converter.RefundResultStorageConverter;
import io.github.loadup.payment.infrastructure.converter.RefundStorageConverter;
import io.github.loadup.payment.infrastructure.task.RefundRecoveryTaskHandler;
import io.github.loadup.testify.fixture.FixtureSession;
import io.github.loadup.testify.fixture.RowKey;
import io.github.loadup.testify.starter.fixture.TestifyTest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Actual collection success, refund persistence, projections and native recovery; no database
 * substitutes.
 */
@TestifyTest(
        classes = {PaymentResultPersistenceIT.Application.class, RefundRecoveryHandlerPersistenceIT.Configuration.class
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "loadup.task.max-attempts=3",
            "loadup.task.lease=PT5S",
            "loadup.task.batch-size=1",
            "loadup.task.task-type=pay.payment.refund.progress",
            "loadup.modules.payment.recovery-polling.jitter-percent=0"
        })
@EnableTestContainers(value = ContainerType.POSTGRESQL, reuse = false)
@ExtendWith(DatabaseResetExtension.class)
class RefundRecoveryHandlerPersistenceIT {
    private static final long REFUND_MINOR = 5000L;
    private final PaymentAcceptanceTransactions transactions;
    private final PaymentAcceptanceGateway payments;
    private final PaymentAttemptGateway attempts;
    private final ChannelBindingManagementGateway bindings;
    private final PaymentAcceptanceCodec codec;
    private final ChannelBindingCodec bindingCodec;
    private final PaymentResultService collectionResults;
    private final PaymentResultGateway collections;
    private final RefundGateway refunds;
    private final RefundResultGateway results;
    private final RefundExecutionLocks locks;
    private final RefundExecutionService execution;
    private final RefundResultService resultService;
    private final RefundProjectionEvents projections;
    private final RefundRecoveryService recovery;
    private final RefundRecoveryGateway cursors;
    private final RefundRecoveryTaskHandler handler;
    private final TaskTemplate tasks;
    private final JdbcTaskRepository taskStore;
    private final TaskProperties taskProperties;
    private final PaymentResultPersistenceIT.ControlledClock clock;
    private final PaymentResultPersistenceIT.RemoteChannel remote;
    private final RefundChannelControl channel;
    private final RefundFaults faults;
    private final JsonMapper json;
    private final JdbcTemplate jdbc;
    private final RecoveryInventoryReader inventory;
    private final FailedRecoveryTaskReader failedRecoveryTasks;
    private final UnknownRecoveryReader unknowns;
    private final FaultingRefundAcceptances acceptances;
    private final PaymentCaptureReader captureReader;

    @Autowired
    RefundRecoveryHandlerPersistenceIT(
            PaymentAcceptanceTransactions transactions,
            PaymentAcceptanceGateway payments,
            PaymentAttemptGateway attempts,
            ChannelBindingManagementGateway bindings,
            PaymentAcceptanceCodec codec,
            ChannelBindingCodec bindingCodec,
            PaymentResultService collectionResults,
            PaymentResultGateway collections,
            RefundGateway refunds,
            RefundResultGateway results,
            RefundExecutionLocks locks,
            RefundExecutionService execution,
            RefundResultService resultService,
            RefundProjectionEvents projections,
            RefundRecoveryService recovery,
            RefundRecoveryGateway cursors,
            RefundRecoveryTaskHandler handler,
            TaskTemplate tasks,
            JdbcTaskRepository taskStore,
            TaskProperties taskProperties,
            PaymentResultPersistenceIT.ControlledClock clock,
            PaymentResultPersistenceIT.RemoteChannel remote,
            RefundChannelControl channel,
            RefundFaults faults,
            JsonMapper json,
            JdbcTemplate jdbc,
            RecoveryInventoryReader inventory,
            FailedRecoveryTaskReader failedRecoveryTasks,
            UnknownRecoveryReader unknowns,
            FaultingRefundAcceptances acceptances,
            PaymentCaptureReader captureReader) {
        this.transactions = transactions;
        this.payments = payments;
        this.attempts = attempts;
        this.bindings = bindings;
        this.codec = codec;
        this.bindingCodec = bindingCodec;
        this.collectionResults = collectionResults;
        this.collections = collections;
        this.refunds = refunds;
        this.results = results;
        this.locks = locks;
        this.execution = execution;
        this.resultService = resultService;
        this.projections = projections;
        this.recovery = recovery;
        this.cursors = cursors;
        this.handler = handler;
        this.tasks = tasks;
        this.taskStore = taskStore;
        this.taskProperties = taskProperties;
        this.clock = clock;
        this.remote = remote;
        this.channel = channel;
        this.faults = faults;
        this.json = json;
        this.jdbc = jdbc;
        this.inventory = inventory;
        this.failedRecoveryTasks = failedRecoveryTasks;
        this.acceptances = acceptances;
        this.captureReader = captureReader;
        this.unknowns = unknowns;
    }

    @BeforeEach
    void resetObservations() {
        clock.reset();
        faults.next.set(null);
        channel.pause.set(null);
        clearInvocations(remote.channels, remote.initial, remote.preparation, remote.actions);
    }

    @AfterEach
    void submittedRefundRecoveryNeverCreatesAnotherFirstSubmission() {
        faults.next.set(null);
        verify(remote.channels, never()).submitRefund(any());
        verify(remote.channels, never()).submit(any());
        verify(remote.channels, never()).recover(any());
        verifyNoInteractions(remote.initial, remote.preparation, remote.actions);
    }

    @ParameterizedTest
    @EnumSource(FailurePoint.class)
    void refundStateCapacitySummaryReceiptAndOutboxRollBackAndOriginalRequestCanRecover(
            FailurePoint point, FixtureSession db) {
        var fixture = seedSubmittedRefund();
        try {
            faults.next.set(point);
            assertThrows(
                    IllegalStateException.class, () -> execution.progress(fixture.requestId(), fixture.refundId()));
            assertNull(faults.next.get());
            assertSubmitted(fixture, db);
            assertRefundCounts(fixture, 0L, 0L, 8L);

            var claimed = claim(fixture, 0L);
            handle(fixture, claimed);
            assertTrue(taskStore.complete(claimed));
            assertSucceeded(fixture, 2L, false, 1L, db);
            assertCursor(fixture, 0L, true);
            var original = channel.observations.get(fixture.refundId());
            var receipt = resultService.record(original);
            assertEquals(RefundReceiptDisposition.APPLIED, receipt.disposition());
            assertEquals(receipt, resultService.record(original));
            execution.progress(fixture.requestId(), fixture.refundId());
            assertSucceeded(fixture, 2L, false, 1L, db);
            verify(remote.channels, times(2)).recoverRefund(eq(fixture.prepared()));
        } finally {
            cancelRemainingTasks(fixture);
        }
    }

    @Test
    void expiredAndReclaimedRefundClaimsCannotSkipCurrentWork(FixtureSession db) {
        var fixture = seedSubmittedRefund();
        try {
            var expired = claim(fixture, 0L);
            clock.advance(Duration.ofSeconds(6));
            expireClaim(jdbc, expired, LocalDateTime.now(clock));
            assertEquals(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> handle(fixture, expired))
                            .getResultCode());
            verifyNoInteractions(remote.channels);
            var current = claim(fixture, 0L);
            assertEquals(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> handle(fixture, expired))
                            .getResultCode());
            verifyNoInteractions(remote.channels);
            handle(fixture, current);
            assertTrue(taskStore.complete(current));
            assertFalse(taskStore.complete(expired));
            assertCursor(fixture, 0L, true);
            assertNativeCount(fixture, 0L);
            assertSucceeded(fixture, 2L, false, 1L, db);
            verify(remote.channels, times(1)).recoverRefund(eq(fixture.prepared()));
        } finally {
            cancelRemainingTasks(fixture);
        }
    }

    @Test
    void oldRefundQueryReturningAfterCurrentGenerationSucceededCannotRefundOrPublishAgain(FixtureSession db)
            throws Exception {
        var fixture = seedSubmittedRefund();
        var original = channel.observations.get(fixture.refundId());
        var unknown = new RefundObservation(
                original.refundId(),
                original.original(),
                original.channelRefundNo(),
                original.originalChannelTransactionNo(),
                ChannelRefundOutcome.Kind.UNKNOWN,
                original.amount(),
                null,
                null,
                RefundObservation.Source.QUERY_RESPONSE,
                "original-unknown",
                "b".repeat(64),
                null);
        channel.observations.put(fixture.refundId(), unknown);
        var pause = new PaymentResultPersistenceIT.PausedQuery();
        channel.pause.set(pause);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var oldClaim = claim(fixture, 0L);
            var oldWorker = workers.submit(() -> handle(fixture, oldClaim));
            try {
                assertTrue(pause.entered.await(10, TimeUnit.SECONDS));
                clock.advance(Duration.ofSeconds(6));
                expireClaim(jdbc, oldClaim, LocalDateTime.now(clock));
                var replacement = claim(fixture, 0L);
                handle(fixture, replacement);
                assertTrue(taskStore.complete(replacement));
                assertCursor(fixture, 1L, false);
                assertNativeCount(fixture, 1L);
                assertRefundCounts(fixture, 0L, 1L, 9L);
                assertReserved(fixture, RefundState.UNKNOWN, 2L, db);

                channel.observations.put(fixture.refundId(), original);
                clock.advance(Duration.ofSeconds(30));
                var current = claim(fixture, 1L);
                handle(fixture, current);
                assertTrue(taskStore.complete(current));
                assertCursor(fixture, 1L, true);
            } finally {
                pause.resume.countDown();
            }
            oldWorker.get(20, TimeUnit.SECONDS);
            assertFalse(taskStore.complete(oldClaim));
            assertSucceeded(fixture, 3L, true, 2L, db);
            assertCursor(fixture, 1L, true);
            assertNativeCount(fixture, 0L);
            transactions.readSnapshot(() -> {
                assertTrue(
                        tasks.find(RefundRecoveryService.TYPE, key(fixture, 2L)).isEmpty());
                assertTrue(
                        tasks.find(RefundRecoveryService.TYPE, key(fixture, 0L)).isEmpty());
                assertTrue(
                        tasks.find(RefundRecoveryService.TYPE, key(fixture, 1L)).isEmpty());
                return true;
            });
            verify(remote.channels, times(3)).recoverRefund(eq(fixture.prepared()));
        } finally {
            pause.resume.countDown();
            channel.pause.set(null);
            cancelRemainingTasks(fixture);
        }
    }

    @Test
    void aFutureRefundGenerationCannotPreventTheOriginalCurrentTask(FixtureSession db) {
        var fixture = seedSubmittedRefund();
        try {
            transactions.writeLocal(() -> {
                tasks.submit(
                        TaskSubmission.scheduled(RefundRecoveryService.TYPE, key(fixture, 1L), AT.minusSeconds(1)));
                return true;
            });
            var future = claim(fixture, 1L);
            assertEquals(
                    SNAPSHOT_INVALID,
                    assertThrows(CommonException.class, () -> handle(fixture, future))
                            .getResultCode());
            assertTrue(taskStore.fail(future, new IllegalStateException("Injected failure")));
            verifyNoInteractions(remote.channels);
            assertCursor(fixture, 0L, false);
            assertSubmitted(fixture, db);
            var current = claim(fixture, 0L);
            handle(fixture, current);
            assertTrue(taskStore.complete(current));
            assertCursor(fixture, 0L, true);
            assertSucceeded(fixture, 2L, false, 1L, db);
        } finally {
            cancelRemainingTasks(fixture);
        }
    }

    @Test
    void anotherReceiptForTheSameRefundFactCannotConsumeCapacityOrRepublishEventsAgain(FixtureSession db) {
        var fixture = seedSubmittedRefund();
        try {
            var current = claim(fixture, 0L);
            handle(fixture, current);
            assertTrue(taskStore.complete(current));
            var fact = channel.observations.get(fixture.refundId());
            var later = new RefundObservation(
                    fact.refundId(),
                    fact.original(),
                    fact.channelRefundNo(),
                    fact.originalChannelTransactionNo(),
                    fact.kind(),
                    fact.amount(),
                    fact.channelRefundTransactionNo(),
                    fact.succeededAt(),
                    RefundObservation.Source.CALLBACK,
                    "same-refund-callback",
                    "e".repeat(64),
                    null);
            var ignored = resultService.record(later);
            assertEquals(RefundReceiptDisposition.IGNORED, ignored.disposition());
            assertEquals(ignored, resultService.record(later));
            assertSucceeded(fixture, 2L, false, 2L, db);
        } finally {
            cancelRemainingTasks(fixture);
        }
    }

    @Test
    void inventoryUsesTheFirstCommittedUnknownTimeAndDoesNotRewriteRefundCapacity(FixtureSession db) {
        var fixture = seedSubmittedRefund();
        try {
            var original = channel.observations.get(fixture.refundId());
            var unknown = new RefundObservation(
                    original.refundId(),
                    original.original(),
                    original.channelRefundNo(),
                    original.originalChannelTransactionNo(),
                    ChannelRefundOutcome.Kind.UNKNOWN,
                    original.amount(),
                    null,
                    null,
                    RefundObservation.Source.QUERY_RESPONSE,
                    "inventory-unknown",
                    "b".repeat(64),
                    null);
            faults.next.set(FailurePoint.AFTER_STATE);
            assertThrows(IllegalStateException.class, () -> resultService.record(unknown));
            assertSubmitted(fixture, db);
            assertNull(jdbc.queryForObject(
                    "SELECT first_unknown_at FROM refund_order WHERE id=?", LocalDateTime.class, fixture.refundId()));
            clock.advance(Duration.ofMinutes(2));
            var firstUnknownAt = now();
            resultService.record(unknown);
            clock.advance(Duration.ofMinutes(1));
            resultService.record(new RefundObservation(
                    unknown.refundId(),
                    unknown.original(),
                    unknown.channelRefundNo(),
                    unknown.originalChannelTransactionNo(),
                    unknown.kind(),
                    unknown.amount(),
                    null,
                    null,
                    unknown.source(),
                    "inventory-unknown-again",
                    "b".repeat(64),
                    null));
            transactions.readSnapshot(() -> {
                var cells = inventory.read();
                var refund = cells.stream()
                        .filter(value -> value.kind() == RecoveryInventoryCell.Kind.REFUND)
                        .findFirst()
                        .orElseThrow();
                assertEquals(1L, refund.unknownCount());
                assertEquals(REFUND_MINOR, refund.nominalAmountMinor());
                assertEquals(firstUnknownAt, refund.oldestUnknownAt());
                var queue = unknowns.list(
                        PaymentRecoveryKind.REFUND_CHILD, new UnknownRecoveryWindow(firstUnknownAt, null, null, 10));
                assertEquals(1, queue.size());
                var child = queue.getFirst();
                assertEquals(fixture.refundId(), child.recordId());
                assertEquals(fixture.refundId(), child.subjectId());
                assertEquals(firstUnknownAt, child.firstUnknownAt());
                assertEquals(REFUND_MINOR, child.amount().getCent());
                assertEquals(0L, child.recoveryGeneration());
                assertFalse(child.recoveryCompleted());
                assertTrue(unknowns.list(
                                PaymentRecoveryKind.REFUND_CHILD,
                                new UnknownRecoveryWindow(firstUnknownAt, child.firstUnknownAt(), child.recordId(), 10))
                        .isEmpty());
                assertEquals(
                        RecoveryInventoryCell.empty(RecoveryInventoryCell.Kind.PAYMENT),
                        cells.stream()
                                .filter(value -> value.kind() == RecoveryInventoryCell.Kind.PAYMENT)
                                .findFirst()
                                .orElseThrow());
                return true;
            });
            assertReserved(fixture, RefundState.UNKNOWN, 2L, db);
            resultService.record(original);
            assertEquals(
                    firstUnknownAt,
                    jdbc.queryForObject(
                            "SELECT first_unknown_at FROM refund_order WHERE id=?",
                            LocalDateTime.class,
                            fixture.refundId()));
            transactions.readSnapshot(() -> {
                assertEquals(
                        RecoveryInventoryCell.empty(RecoveryInventoryCell.Kind.REFUND),
                        inventory.read().stream()
                                .filter(value -> value.kind() == RecoveryInventoryCell.Kind.REFUND)
                                .findFirst()
                                .orElseThrow());
                assertTrue(unknowns.list(
                                PaymentRecoveryKind.REFUND_CHILD, new UnknownRecoveryWindow(now(), null, null, 10))
                        .isEmpty());
                return true;
            });
        } finally {
            cancelRemainingTasks(fixture);
        }
    }

    @Test
    void providerAcceptanceMetadataPreservesFirstReceiptAndLeavesFinancialVersionsAndAuditUntouched(FixtureSession db) {
        var fixture = seedSubmittedRefund();
        try {
            var original = channel.observations.get(fixture.refundId());
            var before = jdbc.queryForMap(
                    "SELECT state,row_version,updated_at FROM refund_order WHERE id = ?", fixture.refundId());
            var first = acceptance(original, ChannelRefundOutcome.Kind.ACCEPTED, "accepted-original", AT);
            var receipt = resultService.record(first);
            assertReserved(fixture, RefundState.PROCESSING, 1L, db);
            assertEquals(
                    before,
                    jdbc.queryForMap(
                            "SELECT state,row_version,updated_at FROM refund_order WHERE id = ?", fixture.refundId()));
            assertEquals(
                    receipt.receiptId(),
                    jdbc.queryForObject(
                            "SELECT receipt_id FROM refund_acceptance_evidence WHERE id = ?",
                            String.class,
                            fixture.refundId()));
            resultService.record(
                    acceptance(original, ChannelRefundOutcome.Kind.ACCEPTED, "accepted-conflict", AT.plusSeconds(1)));
            assertEquals(
                    AT,
                    jdbc.queryForObject(
                                    "SELECT accepted_at FROM refund_acceptance_evidence WHERE id = ?",
                                    Timestamp.class,
                                    fixture.refundId())
                            .toLocalDateTime());
            assertEquals(1L, count("refund_acceptance_evidence", fixture.tenant()));
            assertEquals(
                    1L,
                    jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM refund_result_anomaly WHERE refund_id = ? AND reason_code ="
                                            + " ?",
                                    Long.class,
                                    fixture.refundId(),
                                    "REFUND_ACCEPTANCE_TIME_CONFLICT")
                            .longValue());
            assertEquals(
                    before,
                    jdbc.queryForMap(
                            "SELECT state,row_version,updated_at FROM refund_order WHERE id = ?", fixture.refundId()));
        } finally {
            cancelRemainingTasks(fixture);
        }
    }

    @Test
    void failureAfterAcceptanceInsertRollsBackReceiptClaimStateCapacityAndOutboxTogether(FixtureSession db) {
        var fixture = seedSubmittedRefund();
        try {
            long beforeOutbox = outboxCount();
            var observed = acceptance(
                    channel.observations.get(fixture.refundId()),
                    ChannelRefundOutcome.Kind.SUCCEEDED,
                    "accepted-success",
                    AT);
            acceptances.failAfterWrite.set(fixture.refundId());
            assertThrows(IllegalStateException.class, () -> resultService.record(observed));
            assertReserved(fixture, RefundState.PROCESSING, 1L, db);
            assertRefundCounts(fixture, 0L, 0L, beforeOutbox);
            assertEquals(0L, count("refund_acceptance_evidence", fixture.tenant()));
            resultService.record(observed);
            assertEquals(1L, count("refund_acceptance_evidence", fixture.tenant()));
            assertEquals(1L, count("refund_transaction_claim", fixture.tenant()));
            transactions.readSnapshot(() -> {
                assertEquals(
                        RefundState.SUCCEEDED,
                        refunds.load(fixture.requestId())
                                .request()
                                .children()
                                .getFirst()
                                .state());
                return true;
            });
        } finally {
            acceptances.failAfterWrite.set(null);
            cancelRemainingTasks(fixture);
        }
    }

    @Test
    void reconciliationNeverTurnsASubmittedRefundWithoutChannelAcceptanceDateIntoAnEmptyExport(FixtureSession db) {
        var fixture = seedSubmittedRefund();
        try {
            clock.advance(Duration.ofDays(2));
            var read = sourceCapture(fixture, AT);
            assertEquals(PaymentCaptureBlocker.REFUND_ACCEPTANCE_MISSING, read.blocker());
            assertEquals(fixture.refundId(), read.blockerSubjectId());
            assertTrue(read.lines().isEmpty());
            assertSubmitted(fixture, db);
        } finally {
            cancelRemainingTasks(fixture);
        }
    }

    @Test
    void reconciliationRefundDayComesFromAcceptedAtAndPendingStatusIsNotExportedAsSuccess(FixtureSession db) {
        var fixture = seedSubmittedRefund();
        try {
            clock.advance(Duration.ofDays(2));
            var acceptedAt = AT.plusDays(1);
            var original = channel.observations.get(fixture.refundId());
            resultService.record(
                    acceptance(original, ChannelRefundOutcome.Kind.ACCEPTED, "accepted-next-day", acceptedAt));
            var oldDay = sourceCapture(fixture, AT);
            var refundDay = sourceCapture(fixture, acceptedAt);
            assertNull(oldDay.blocker());
            assertEquals(1L, oldDay.paymentCount());
            assertEquals(0L, oldDay.refundCount());
            assertNull(refundDay.blocker());
            assertEquals(0L, refundDay.paymentCount());
            assertEquals(1L, refundDay.refundCount());
            var row = refundDay.lines().getFirst();
            assertEquals(PaymentLedgerStatus.PROCESSING, row.status());
            assertEquals(acceptedAt, row.sourceAt());
            assertEquals(fixture.prepared().channelRefundNo(), row.channelRefundNo());
            assertEquals(original.originalChannelTransactionNo(), row.channelTransactionNo());
            assertEquals(REFUND_MINOR, row.amount().getCent());
            assertSubmitted(fixture, db);
            var success = new RefundObservation(
                    original.refundId(),
                    original.original(),
                    original.channelRefundNo(),
                    original.originalChannelTransactionNo(),
                    ChannelRefundOutcome.Kind.SUCCEEDED,
                    original.amount(),
                    original.channelRefundTransactionNo(),
                    acceptedAt.plusMinutes(1),
                    RefundObservation.Source.QUERY_RESPONSE,
                    "refund-succeeded-next-day",
                    "c".repeat(64),
                    acceptedAt);
            resultService.record(success);
            assertEquals(
                    PaymentLedgerStatus.SUCCEEDED,
                    sourceCapture(fixture, acceptedAt).lines().getFirst().status());
            assertEquals(PaymentLedgerStatus.PROCESSING, row.status());
            resultService.record(new RefundObservation(
                    success.refundId(),
                    success.original(),
                    success.channelRefundNo(),
                    success.originalChannelTransactionNo(),
                    success.kind(),
                    success.amount(),
                    success.channelRefundTransactionNo(),
                    success.succeededAt(),
                    success.source(),
                    "conflicting-acceptance-date",
                    "d".repeat(64),
                    acceptedAt.plusSeconds(1)));
            var conflict = sourceCapture(fixture, acceptedAt);
            assertEquals(PaymentCaptureBlocker.REFUND_ACCEPTANCE_CONFLICT, conflict.blocker());
            assertTrue(conflict.lines().isEmpty());
        } finally {
            cancelRemainingTasks(fixture);
        }
    }

    private PaymentCaptureRead sourceCapture(RefundFixture fixture, LocalDateTime sourceAt) {
        var day = sourceAt.atZone(clock.getZone())
                .withZoneSameInstant(ZoneOffset.ofHours(8))
                .toLocalDate();
        var scope = new PaymentCaptureScope(
                fixture.prepared().original().channel(),
                fixture.prepared().original().accountScopeHash(),
                day,
                PaymentCaptureScope.WECHAT_ALL,
                clock.getZone().getId());
        return transactions.readSnapshot(10, () -> captureReader.read(scope));
    }

    private RefundObservation acceptance(
            RefundObservation value, ChannelRefundOutcome.Kind kind, String key, LocalDateTime acceptedAt) {
        return new RefundObservation(
                value.refundId(),
                value.original(),
                value.channelRefundNo(),
                value.originalChannelTransactionNo(),
                kind,
                value.amount(),
                kind == ChannelRefundOutcome.Kind.SUCCEEDED ? value.channelRefundTransactionNo() : null,
                kind == ChannelRefundOutcome.Kind.SUCCEEDED ? value.succeededAt() : null,
                value.source(),
                key,
                value.sourceDigest(),
                acceptedAt);
    }

    @Test
    void failedRecoveryListingUsesCurrentRefundGenerationAndSkipsTerminalPayment() {
        var fixture = seedSubmittedRefund();
        var payment = fixture.payment().command().paymentId();
        String originalBiz = key(fixture, 0);
        String currentBiz = key(fixture, 1);
        var nextAt = AT.plusSeconds(1);
        transactions.writeLocal(() -> {
            // Keep the old failed row to verify that only the current generation is projected.
            var before = cursors.lock(fixture.refundId()).orElseThrow();
            cursors.update(before, before.schedule(nextAt, 0));
            tasks.submit(TaskSubmission.scheduled(RefundRecoveryService.TYPE, currentBiz, nextAt));
            jdbc.update("""
                UPDATE loadup_task SET status = 'FAILED', attempts = max_attempts
                WHERE task_type = ? AND biz_id IN (?, ?)
                """, RefundRecoveryService.TYPE, originalBiz, currentBiz);
            jdbc.update("""
                INSERT INTO payment_recovery_cursor (id, created_at, updated_at, generation, due_at, completed)
                VALUES (?, ?, ?, 0, ?, FALSE)
                """, payment, AT, AT, AT);
            tasks.submit(TaskSubmission.scheduled(PaymentRecoveryService.TYPE, payment + ".0", AT));
            jdbc.update("""
                UPDATE loadup_task SET status = 'FAILED', attempts = max_attempts
                WHERE task_type = ? AND biz_id = ?
                """, PaymentRecoveryService.TYPE, payment + ".0");
            return true;
        });
        transactions.readSnapshot(() -> {
            assertTrue(failedRecoveryTasks
                    .find(PaymentRecoveryKind.COLLECTION, null, 2, nextAt)
                    .isEmpty());
            var rows = failedRecoveryTasks.find(PaymentRecoveryKind.REFUND_CHILD, null, 2, nextAt);
            assertEquals(1, rows.size());
            var item = rows.getFirst();
            assertEquals(fixture.refundId(), item.subjectId());
            assertEquals(1, item.generation());
            assertEquals(currentBiz, item.task().bizId());
            assertTrue(item.retryable());
            assertTrue(failedRecoveryTasks
                    .find(PaymentRecoveryKind.REFUND_CHILD, item.task().id(), 2, nextAt)
                    .isEmpty());
            return true;
        });
    }

    @Test
    void deliveryInventoryAndRowLocksKeepFinancialAndProjectionRoutesSeparate() {
        String payload = "{\"immutable\":true}";
        var financial = PaymentRecoveryKind.FINANCIAL_DELIVERY;
        var projection = PaymentRecoveryKind.PROJECTION_DELIVERY;
        var delivery = transactions.writeLocal(() -> {
            String id = tasks.submit(new TaskSubmission(PaymentDeliveryRoutes.LIMIT, id("delivery"), payload, AT));
            jdbc.update("UPDATE loadup_task SET status = 'FAILED', attempts = max_attempts WHERE id = ?", id);
            assertFalse(failedRecoveryTasks.lockDelivery(projection, id));
            return id;
        });
        var views = transactions.writeLocal(() -> {
            var ids = new ArrayList<String>();
            for (String route : List.of(
                    PaymentDeliveryRoutes.REALTIME,
                    PaymentDeliveryRoutes.REFUND_CHILD,
                    PaymentDeliveryRoutes.REFUND_SUMMARY)) {
                String id = tasks.submit(new TaskSubmission(route, id("view"), payload, AT));
                jdbc.update("UPDATE loadup_task SET status = 'FAILED', attempts = max_attempts WHERE id = ?", id);
                assertFalse(failedRecoveryTasks.lockDelivery(financial, id));
                ids.add(id);
            }
            return ids;
        });
        transactions.readSnapshot(() -> {
            var list = failedRecoveryTasks.find(PaymentRecoveryKind.FINANCIAL_DELIVERY, null, 100, AT);
            assertEquals(
                    List.of(delivery),
                    list.stream().map(item -> item.task().id()).toList());
            assertTrue(list.getFirst().retryable());
            var projections = failedRecoveryTasks.find(projection, null, 100, AT);
            assertEquals(
                    views.stream().sorted().toList(),
                    projections.stream().map(item -> item.task().id()).toList());
            assertTrue(projections.stream().allMatch(item -> item.kind() == projection && item.retryable()));
            return true;
        });
        transactions.writeLocal(() -> {
            assertTrue(failedRecoveryTasks.lockDelivery(financial, delivery));
            for (String view : views) {
                assertTrue(failedRecoveryTasks.lockDelivery(projection, view));
                tasks.retryFailed(view, "test-operator", "Replay original projection");
            }
            tasks.retryFailed(delivery, "test-operator", "Replay original limit result");
            return true;
        });
        var replayIds = new ArrayList<>(views);
        replayIds.add(delivery);
        for (String id : replayIds) {
            var replay = tasks.find(id).orElseThrow();
            assertEquals(TaskStatus.PENDING, replay.status());
            assertEquals(payload, replay.payload());
        }
    }

    private RefundFixture seedSubmittedRefund() {
        var payment = FinancialPersistenceFixtures.prepared(codec, bindingCodec);
        transactions.writeLocal(() -> {
            bindings.insertHead(payment.head());
            bindings.insertRevision(payment.revision());
            payments.insertParent(new StoredPaymentGate(
                    id("parent"),
                    payment.command().payeeMerchantId(),
                    "acquire",
                    PaymentExecutionGate.init(payment.command().orderId(), null).open(),
                    0L));
            payments.insertPaymentGate(new StoredPaymentGate(
                    id("gate"),
                    payment.command().payeeMerchantId(),
                    "acquire",
                    PaymentExecutionGate.init(
                                    payment.command().orderId(),
                                    payment.command().paymentId())
                            .open(),
                    0L));
            payments.insert(payment.payment());
            attempts.insert(payment.attempt());
            attempts.update(payment.attempt().beginSubmission(1L, "d".repeat(64), RiskDecision.notConnected(), AT), 0L);
            return true;
        });
        var identity = payment.attempt().attempt().identity();
        var success = new PaymentObservation(
                identity,
                ChannelPaymentOutcome.Kind.SUCCEEDED,
                payment.payment().payment().amount(),
                id("collection-transaction"),
                AT,
                PaymentObservation.Source.QUERY_RESPONSE,
                "original-payment-success",
                "c".repeat(64));
        collectionResults.record(success);
        var fixture = transactions.writeLocal(() -> {
            payments.lockParent(payment.command().orderId()).orElseThrow();
            var capacity = refunds.lockCapacities(payment.command().orderId()).getFirst();
            var amount = Money.ofMinor(REFUND_MINOR, "CNY");
            var item = new FifoRefundPolicy()
                    .plan(
                            payment.command().orderId(),
                            payment.command().payeeMerchantId(),
                            amount,
                            true,
                            List.of(capacity))
                    .getFirst();
            String requestId = id("refund-request");
            var refund = RefundOrder.init(
                    id("refund"),
                    requestId,
                    item.paymentId(),
                    item.amount(),
                    UUID.randomUUID().toString().replace("-", ""));
            var child =
                    new StoredRefundChild(refund, 1, identity, success.channelTransactionNo(), success.succeededAt());
            var request = RefundRequest.init(
                    requestId,
                    payment.command().orderId(),
                    payment.command().payeeMerchantId(),
                    requestId,
                    amount,
                    List.of(refund));
            String terms = json.writeValueAsString(payment.command().admittedTerms());
            var stored = new StoredRefundRequest(
                    request,
                    "CUSTOMER_REQUEST",
                    codec.checksum(requestId),
                    "a".repeat(64),
                    payment.command().admissionId(),
                    terms,
                    codec.checksum(terms),
                    AT,
                    List.of(child));
            refunds.insertPlan(
                    stored, List.of(new RefundCapacityReservation(capacity, capacity.reserve(REFUND_MINOR))));
            projections.planned(stored, payment.payment().payment().amount());
            recovery.register(stored);
            var locked = locks.lock(requestId, refund.id());
            var submitting = refund.beginSubmission();
            var change = new RefundProgressChange(
                    locked.child(),
                    submitting,
                    request,
                    request.apply(submitting),
                    locked.capacity(),
                    locked.capacity(),
                    AT,
                    null,
                    null);
            results.update(change);
            projections.changed(change);
            return new RefundFixture(
                    payment,
                    requestId,
                    refund.id(),
                    new PreparedChannelRefund(
                            identity,
                            refund.id(),
                            refund.channelRefundNo(),
                            amount,
                            capacity.succeededAmount(),
                            success.channelTransactionNo()));
        });
        var prepared = fixture.prepared();
        channel.originals.put(fixture.refundId(), prepared);
        channel.observations.put(
                fixture.refundId(),
                new RefundObservation(
                        prepared.refundId(),
                        prepared.original(),
                        prepared.channelRefundNo(),
                        prepared.originalChannelTransactionNo(),
                        ChannelRefundOutcome.Kind.SUCCEEDED,
                        prepared.amount(),
                        id("refund-transaction"),
                        AT,
                        RefundObservation.Source.QUERY_RESPONSE,
                        "original-refund-success",
                        "c".repeat(64),
                        null));
        return fixture;
    }

    private void assertSubmitted(RefundFixture fixture, FixtureSession db) {
        assertReserved(fixture, RefundState.PROCESSING, 1L, db);
    }

    private void assertReserved(RefundFixture fixture, RefundState state, long version, FixtureSession db) {
        transactions.readSnapshot(() -> {
            var stored = refunds.load(fixture.requestId());
            assertEquals(RefundRequestState.PROCESSING, stored.request().state());
            assertEquals(version, stored.request().version());
            assertEquals(state, stored.request().children().getFirst().state());
            assertEquals(version, stored.request().children().getFirst().version());
            assertEquals(
                    fixture.prepared().channelRefundNo(),
                    stored.request().children().getFirst().channelRefundNo());
            var capacity = collections
                    .capacity(fixture.payment().command().paymentId())
                    .orElseThrow();
            assertEquals(REFUND_MINOR, capacity.reservedMinor());
            assertEquals(0L, capacity.refundedMinor());
            assertEquals(1L, capacity.version());
            var summaryKey = RowKey.of(
                    "order_refund_summary",
                    "order_id",
                    fixture.payment().command().orderId());
            var rows = db.assertNow();
            rows.expect(summaryKey, "refunded_minor", 0L);
            rows.expect(summaryKey, "reserved_minor", REFUND_MINOR);
            rows.expect(summaryKey, "row_version", 1L);
            assertOriginalPayment(fixture);
            return true;
        });
    }

    private void assertSucceeded(
            RefundFixture fixture, long version, boolean hadUnknown, long receiptCount, FixtureSession db) {
        transactions.readSnapshot(() -> {
            var stored = refunds.load(fixture.requestId());
            assertEquals(RefundRequestState.SUCCEEDED, stored.request().state());
            assertEquals(version, stored.request().version());
            assertEquals(REFUND_MINOR, stored.request().succeededMinor());
            var refund = stored.request().children().getFirst();
            assertEquals(RefundState.SUCCEEDED, refund.state());
            assertEquals(version, refund.version());
            assertEquals(fixture.prepared().channelRefundNo(), refund.channelRefundNo());
            var claim = results.claim(fixture.refundId()).orElseThrow();
            assertEquals(refund.terminalEvidenceId(), claim.receiptId());
            assertEquals(fixture.prepared().original(), claim.original());
            var capacity = collections
                    .capacity(fixture.payment().command().paymentId())
                    .orElseThrow();
            assertEquals(REFUND_MINOR, capacity.refundedMinor());
            assertEquals(0L, capacity.reservedMinor());
            assertEquals(5000L, capacity.availableMinor());
            assertEquals(2L, capacity.version());
            var summaryKey = RowKey.of(
                    "order_refund_summary",
                    "order_id",
                    fixture.payment().command().orderId());
            var rows = db.assertNow();
            rows.expect(summaryKey, "refunded_minor", REFUND_MINOR);
            rows.expect(summaryKey, "reserved_minor", 0L);
            rows.expect(summaryKey, "row_version", 2L);
            assertOriginalPayment(fixture);
            return true;
        });
        assertRefundCounts(fixture, 1L, receiptCount, hadUnknown ? 15L : 14L);
        transactions.readSnapshot(() -> {
            assertTarget(fixture, PaymentDeliveryRoutes.REFUND_CHILD, hadUnknown ? 4L : 3L);
            assertTarget(fixture, PaymentDeliveryRoutes.REFUND_SUMMARY, 2L);
            assertTarget(fixture, PaymentDeliveryRoutes.REFUND_FEE, 2L);
            assertTarget(fixture, PaymentDeliveryRoutes.REFUND_MERCHANT, 2L);
            assertTarget(fixture, PaymentDeliveryRoutes.REFUND_LIMIT, 1L);
            return true;
        });
    }

    private void assertOriginalPayment(RefundFixture fixture) {
        var payment = payments.find(fixture.payment().command().paymentId()).orElseThrow();
        assertEquals(PaymentState.SUCCEEDED, payment.payment().state());
        assertEquals(10000L, payment.payment().amount().getCent());
        assertEquals(2L, payment.payment().version());
        assertEquals(
                fixture.payment().attempt().attempt().id(), payment.payment().successfulAttemptId());
    }

    private void assertRefundCounts(RefundFixture fixture, long claims, long receipts, long outbox) {
        transactions.readSnapshot(() -> {
            assertEquals(claims, count("refund_transaction_claim", fixture.tenant()));
            assertEquals(receipts, count("refund_channel_receipt", fixture.tenant()));
            assertEquals(0L, count("refund_result_anomaly", fixture.tenant()));
            assertEquals(outbox, outboxCount());
            return true;
        });
    }

    private long outboxCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM loadup_task WHERE payload IS NOT NULL", Long.class);
    }

    private long count(String table, String tenant) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private void assertTarget(RefundFixture fixture, String type, long expected) {
        assertEquals(
                expected,
                jdbc.queryForObject("SELECT COUNT(*) FROM loadup_task WHERE task_type = ?", Long.class, type)
                        .longValue());
    }

    private JdbcTaskRepository.Claim claim(RefundFixture fixture, long generation) {
        var claimed = taskStore.claim(List.of(RefundRecoveryService.TYPE)).orElseThrow();
        assertEquals(RefundRecoveryService.TYPE, claimed.event().taskType());
        assertEquals(key(fixture, generation), claimed.event().bizId());
        return claimed;
    }

    private void handle(RefundFixture fixture, JdbcTaskRepository.Claim claimed) {
        transactions.guarded(() -> {
            handler.handle(claimed.event());
            return true;
        });
    }

    private void assertCursor(RefundFixture fixture, long generation, boolean completed) {
        transactions.readSnapshot(() -> {
            var cursor = cursors.find(fixture.refundId()).orElseThrow();
            assertEquals(generation, cursor.generation());
            assertEquals(completed, cursor.completed());
            var task = tasks.find(RefundRecoveryService.TYPE, key(fixture, generation));
            if (completed) {
                assertTrue(task.isEmpty());
            } else {
                assertEquals(cursor.dueAt(), task.orElseThrow().nextExecuteAt());
            }
            return true;
        });
    }

    private void assertNativeCount(RefundFixture fixture, long expected) {
        transactions.readSnapshot(() -> {
            assertEquals(
                    expected,
                    jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM loadup_task WHERE task_type = ?",
                                    Long.class,
                                    RefundRecoveryService.TYPE)
                            .longValue());
            return true;
        });
    }

    private void cancelRemainingTasks(RefundFixture fixture) {
        transactions.writeLocal(() -> {
            for (long generation = 0; generation <= 2; generation++) {
                tasks.find(RefundRecoveryService.TYPE, key(fixture, generation))
                        .ifPresent(task -> tasks.cancel(task.id()));
            }
            return true;
        });
    }

    private String key(RefundFixture fixture, long generation) {
        return new RefundRecoveryKey(fixture.refundId(), generation).bizId();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    enum FailurePoint {
        AFTER_CLAIM,
        AFTER_STATE,
        AFTER_OUTBOX,
        AFTER_RECEIPT
    }

    private record RefundFixture(
            FinancialPersistenceFixtures.Fixture payment,
            String requestId,
            String refundId,
            PreparedChannelRefund prepared) {
        String tenant() {
            return payment.tenant();
        }

        @Override
        public String toString() {
            return ToStringAsJson.reflectionToString(this);
        }
    }

    static class RefundFaults {
        final AtomicReference<FailurePoint> next = new AtomicReference<>();

        void after(FailurePoint point) {
            if (next.compareAndSet(point, null)) {
                throw new IllegalStateException("Injected after refund " + point);
            }
        }
    }

    static class FaultingRefundResults extends RefundResultGatewayImpl {
        private final RefundFaults faults;

        FaultingRefundResults(
                NamedParameterJdbcTemplate jdbc,
                RefundResultStorageConverter converter,
                RefundStorageConverter storage,
                Clock clock,
                Clock databaseClock,
                RefundFaults faults) {
            super(jdbc, converter, storage, clock, databaseClock);
            this.faults = faults;
        }

        @Override
        public void insertClaim(RefundTransactionClaim claim) {
            super.insertClaim(claim);
            faults.after(FailurePoint.AFTER_CLAIM);
        }

        @Override
        public void update(RefundProgressChange change) {
            super.update(change);
            faults.after(FailurePoint.AFTER_STATE);
        }

        @Override
        public void insertReceipt(RefundChannelReceipt receipt) {
            super.insertReceipt(receipt);
            faults.after(FailurePoint.AFTER_RECEIPT);
        }
    }

    static class FaultingRefundProjections extends RefundProjectionEvents {
        private final RefundFaults faults;

        FaultingRefundProjections(
                RefundSummaryGateway summaries,
                RefundSnapshotReader reader,
                RefundProjectionConverter converter,
                TaskTemplate outbox,
                IdGenerator ids,
                PaymentAcceptanceGateway payments,
                RefundSettlementConverter financial,
                RefundFinancialEvidenceVerifier evidence,
                RefundFaults faults) {
            super(
                    summaries,
                    reader,
                    converter,
                    outbox,
                    ids,
                    payments,
                    financial,
                    PaymentFactRoutes.defaults(),
                    evidence);
            this.faults = faults;
        }

        public void changed(RefundProgressChange change) {
            super.changed(change);
            faults.after(FailurePoint.AFTER_OUTBOX);
        }
    }

    static class FaultingRefundAcceptances extends RefundAcceptanceGatewayImpl {
        final AtomicReference<String> failAfterWrite = new AtomicReference<>();

        FaultingRefundAcceptances(
                NamedParameterJdbcTemplate jdbc,
                RefundAcceptanceStorageConverter converter,
                RefundStorageConverter storage,
                Clock databaseClock) {
            super(jdbc, converter, storage, databaseClock);
        }

        @Override
        public boolean remember(RefundAcceptanceEvidence value, long expected) {
            boolean result = super.remember(value, expected);
            String target = failAfterWrite.get();
            if (value.refundId().equals(target) && failAfterWrite.compareAndSet(target, null)) {
                throw new IllegalStateException("Injected after actual acceptance evidence insert");
            }
            return result;
        }
    }

    static class RefundChannelControl {
        final Map<String, PreparedChannelRefund> originals = new ConcurrentHashMap<>();
        final Map<String, RefundObservation> observations = new ConcurrentHashMap<>();
        final AtomicReference<PaymentResultPersistenceIT.PausedQuery> pause = new AtomicReference<>();

        RefundChannelControl(PaymentResultPersistenceIT.RemoteChannel remote) {
            when(remote.channels.canRefund(any())).thenAnswer(call -> {
                assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                return true;
            });
            when(remote.channels.recoverRefund(any())).thenAnswer(call -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                PreparedChannelRefund request = call.getArgument(0);
                assertEquals(originals.get(request.refundId()), request);
                var fact = observations.get(request.refundId());
                var blocked = pause.getAndSet(null);
                if (blocked != null) {
                    blocked.waitForRelease();
                }
                return fact;
            });
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import({
        PaymentCaptureReaderImpl.class,
        FailedRecoveryTaskReaderImpl.class,
        RefundGatewayImpl.class,
        RefundSnapshotReaderImpl.class,
        RefundSummaryGatewayImpl.class,
        RefundRecoveryGatewayImpl.class,
        RefundResultCodecImpl.class,
        RefundExecutionLocks.class,
        RefundExecutionService.class,
        RefundResultService.class,
        RefundRecoveryService.class,
        RefundRecoveryTaskHandler.class
    })
    static class Configuration {
        @Bean
        FaultingRefundAcceptances refundAcceptances(
                NamedParameterJdbcTemplate jdbc,
                RefundAcceptanceStorageConverter converter,
                RefundStorageConverter storage,
                Clock databaseClock) {
            return new FaultingRefundAcceptances(jdbc, converter, storage, databaseClock);
        }

        @Bean
        RefundFaults refundFaults() {
            return new RefundFaults();
        }

        @Bean
        RefundChannelControl refundChannelControl(PaymentResultPersistenceIT.RemoteChannel remote) {
            return new RefundChannelControl(remote);
        }

        @Bean
        RefundResultGateway refundResults(
                NamedParameterJdbcTemplate jdbc,
                RefundResultStorageConverter converter,
                RefundStorageConverter storage,
                Clock clock,
                Clock databaseClock,
                RefundFaults faults) {
            return new FaultingRefundResults(jdbc, converter, storage, clock, databaseClock, faults);
        }

        @Bean
        RefundProjectionEvents refundProjections(
                RefundSummaryGateway summaries,
                RefundSnapshotReader reader,
                RefundProjectionConverter converter,
                TaskTemplate outbox,
                IdGenerator ids,
                PaymentAcceptanceGateway payments,
                RefundSettlementConverter financial,
                RefundResultGateway results,
                RefundFaults faults) {
            return new FaultingRefundProjections(
                    summaries,
                    reader,
                    converter,
                    outbox,
                    ids,
                    payments,
                    financial,
                    new RefundFinancialEvidenceVerifier(results),
                    faults);
        }
    }
}
