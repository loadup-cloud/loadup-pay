/*
 * Copyright (C) 2026 LoadUp Cloud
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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.domain.model.RefundReceiptDisposition.APPLIED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.task.JdbcTaskRepository;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.components.testcontainers.annotation.ContainerType;
import io.github.loadup.components.testcontainers.annotation.EnableTestContainers;
import io.github.loadup.contracts.commercial.terms.AdmittedOrderTermsDTO;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.app.config.RecoveryPollingConfiguration;
import io.github.loadup.payment.app.converter.RefundExecutionConverter;
import io.github.loadup.payment.app.model.RefundResultApplication;
import io.github.loadup.payment.app.model.UnknownRecoveryWindow;
import io.github.loadup.payment.app.port.OutboundCallDeadline;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.app.port.UnknownRecoveryReader;
import io.github.loadup.payment.app.service.PaymentAcceptanceTransactions;
import io.github.loadup.payment.app.service.RecoveryExecutionMetrics;
import io.github.loadup.payment.app.service.RefundExecutionEvents;
import io.github.loadup.payment.app.service.RefundExecutionService;
import io.github.loadup.payment.app.service.RefundRecoveryService;
import io.github.loadup.payment.app.service.RefundResultService;
import io.github.loadup.payment.client.command.PaymentExecuteCommand;
import io.github.loadup.payment.client.enums.PaymentRecoveryKind;
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.gateway.RefundRecoveryGateway;
import io.github.loadup.payment.domain.gateway.RefundResultGateway;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.RefundChannelReceipt;
import io.github.loadup.payment.domain.model.RefundOrder;
import io.github.loadup.payment.domain.model.RefundReceiptDisposition;
import io.github.loadup.payment.domain.model.RefundRecoveryKey;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import io.github.loadup.payment.execution.model.RefundObservation;
import io.github.loadup.payment.execution.model.VerifiedChannelRefundNotification;
import io.github.loadup.payment.infrastructure.codec.PaymentAcceptanceCodecImpl;
import io.github.loadup.payment.infrastructure.codec.RefundResultCodecImpl;
import io.github.loadup.payment.infrastructure.converter.RefundResultStorageConverter;
import io.github.loadup.payment.infrastructure.task.RefundRecoveryTaskHandler;
import io.github.loadup.testify.fixture.FixtureSession;
import io.github.loadup.testify.fixture.RowKey;
import io.github.loadup.testify.starter.TestifyTest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.PersistenceExceptionTranslationAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@TestifyTest(
        classes = RefundRecoveryHandlerPersistenceIT.Application.class,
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
    private static final String SOURCE_DIGEST = "c".repeat(64);

    private final UnknownRecoveryReader unknowns;
    private final PaymentAcceptanceTransactions transactions;
    private final ChannelRefundExecutionGateway executions;
    private final RefundResultGateway results;
    private final FaultInjectingRefundResultGateway faultResults;
    private final RefundRecoveryGateway cursors;
    private final RefundResultService resultService;
    private final RefundRecoveryService recovery;
    private final RefundRecoveryTaskHandler handler;
    private final TaskTemplate tasks;
    private final JdbcTaskRepository taskStore;
    private final JdbcTemplate jdbc;
    private final PaymentAcceptanceCodec acceptanceCodec;
    private final Clock clock;
    private final RemoteChannel remote;

    @Autowired
    RefundRecoveryHandlerPersistenceIT(
            UnknownRecoveryReader unknowns,
            PaymentAcceptanceTransactions transactions,
            ChannelRefundExecutionGateway executions,
            RefundResultGateway results,
            FaultInjectingRefundResultGateway faultResults,
            RefundRecoveryGateway cursors,
            RefundResultService resultService,
            RefundRecoveryService recovery,
            RefundRecoveryTaskHandler handler,
            TaskTemplate tasks,
            JdbcTaskRepository taskStore,
            JdbcTemplate jdbc,
            PaymentAcceptanceCodec acceptanceCodec,
            Clock clock,
            RemoteChannel remote) {
        this.unknowns = unknowns;
        this.transactions = transactions;
        this.executions = executions;
        this.results = results;
        this.faultResults = faultResults;
        this.cursors = cursors;
        this.resultService = resultService;
        this.recovery = recovery;
        this.handler = handler;
        this.tasks = tasks;
        this.taskStore = taskStore;
        this.jdbc = jdbc;
        this.acceptanceCodec = acceptanceCodec;
        this.clock = clock;
        this.remote = remote;
    }

    @BeforeEach
    void resetState() {
        reset(remote.channels);
        faultResults.resetFault();
    }

    @Test
    void normalRefundSuccessCommitsUniqueClaimReceiptEventAndCompletedCursorWithoutSuccessor(FixtureSession db) {
        var fixture = seed();
        var success = successObservation(
                fixture, RefundObservation.Source.SUBMIT_RESPONSE, "submit-receipt", id("refund-txn"), fixture.now());
        when(remote.channels.canRefund(fixture.prepared())).thenReturn(true);
        when(remote.channels.submitRefund(fixture.prepared())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(fixture.prepared(), call.getArgument(0));
            return success;
        });
        when(remote.channels.recoverRefund(any())).thenThrow(new AssertionError("unexpected refund recovery"));
        when(remote.channels.queryRefund(any())).thenThrow(new AssertionError("unexpected refund query"));

        var claimed = claim(fixture);
        handle(claimed);
        assertTrue(taskStore.complete(claimed));

        verify(remote.channels, times(1)).canRefund(fixture.prepared());
        verifySubmitOnce(fixture);
        verify(remote.channels, never()).recoverRefund(any());
        verify(remote.channels, never()).queryRefund(any());

        var events = List.of(RefundState.PROCESSING, RefundState.SUCCEEDED);
        assertSuccessAndReplay(db, fixture, success, events);
        verify(remote.channels, times(1)).canRefund(fixture.prepared());
        verifySubmitOnce(fixture);
        verify(remote.channels, never()).recoverRefund(any());
        verify(remote.channels, never()).queryRefund(any());
    }

    @Test
    void lostSubmitResponseStaysUnknownUntilExpiredClaimReclaimRecoversTheOriginalRequest(FixtureSession db) {
        var fixture = seed();
        var querySuccess = successObservation(
                fixture,
                RefundObservation.Source.QUERY_RESPONSE,
                "query-receipt",
                id("refund-query-txn"),
                fixture.now());
        when(remote.channels.canRefund(fixture.prepared())).thenReturn(true);
        when(remote.channels.submitRefund(fixture.prepared())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(fixture.prepared(), call.getArgument(0));
            throw new IllegalStateException("channel accepted refund but submit response was lost");
        });
        when(remote.channels.recoverRefund(fixture.prepared())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(fixture.prepared(), call.getArgument(0));
            return querySuccess;
        });
        when(remote.channels.queryRefund(any())).thenThrow(new AssertionError("queryRefund is not recovery"));

        var oldClaim = claim(fixture);
        var failure = assertThrows(CommonException.class, () -> handle(oldClaim));
        assertEquals(DEPENDENCY_UNAVAILABLE, failure.getResultCode());
        verifySubmitOnce(fixture);
        verify(remote.channels, never()).recoverRefund(any());
        verify(remote.channels, never()).queryRefund(any());

        assertStoredExecution(fixture, RefundState.UNKNOWN, 2L, null, null, null);
        assertTableCounts(fixture, 0L, 0L, 0L, 0L);
        assertCursor(fixture, false);
        assertTaskStillRunning(fixture, oldClaim);
        assertEquals(1L, nativeTaskCount(fixture));
        assertEquals(
                fixture.now(),
                jdbc.queryForObject(
                        "SELECT first_unknown_at FROM payment_refund_order WHERE id = ?",
                        LocalDateTime.class,
                        fixture.refundId()));
        assertPublishedEvents(fixture, List.of(RefundState.PROCESSING, RefundState.UNKNOWN), null, null);

        reclaim(fixture, oldClaim);
        verify(remote.channels, times(2)).canRefund(fixture.prepared());
        verifySubmitOnce(fixture);
        verifyRecoverOnce(fixture);
        verify(remote.channels, never()).queryRefund(any());

        var events = List.of(RefundState.PROCESSING, RefundState.UNKNOWN, RefundState.SUCCEEDED);
        assertSuccessAndReplay(db, fixture, querySuccess, events);
        verify(remote.channels, times(2)).canRefund(fixture.prepared());
        verifySubmitOnce(fixture);
        verifyRecoverOnce(fixture);
        verify(remote.channels, never()).queryRefund(any());
    }

    @Test
    void receiptInsertFaultRollsBackResultTransactionAndReclaimQueriesSameChannelTransaction(FixtureSession db) {
        var fixture = seed();
        var transactionNo = id("refund-txn");
        var firstSuccess = successObservation(
                fixture, RefundObservation.Source.SUBMIT_RESPONSE, "submit-receipt", transactionNo, fixture.now());
        var querySuccess = successObservation(
                fixture, RefundObservation.Source.QUERY_RESPONSE, "query-receipt", transactionNo, fixture.now());
        when(remote.channels.canRefund(fixture.prepared())).thenReturn(true);
        when(remote.channels.submitRefund(fixture.prepared())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(fixture.prepared(), call.getArgument(0));
            return firstSuccess;
        });
        when(remote.channels.recoverRefund(fixture.prepared())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(fixture.prepared(), call.getArgument(0));
            return querySuccess;
        });
        when(remote.channels.queryRefund(any())).thenThrow(new AssertionError("queryRefund is not recovery"));

        var oldClaim = claim(fixture);
        faultResults.failOnceOnReceiptInsert();
        assertThrows(ReceiptInsertFault.class, () -> handle(oldClaim));
        verifySubmitOnce(fixture);
        verify(remote.channels, never()).recoverRefund(any());
        verify(remote.channels, never()).queryRefund(any());

        assertStoredExecution(fixture, RefundState.PROCESSING, 1L, null, null, null);
        transactions.readSnapshot(() -> {
            var kind = PaymentRecoveryKind.REFUND_CHILD;
            var at = fixture.now();
            var rows = unknowns.list(kind, new UnknownRecoveryWindow(at, null, null, 1));
            assertEquals(1, rows.size());
            assertEquals(fixture.refundId(), rows.getFirst().recordId());
            assertEquals("PROCESSING", rows.getFirst().state());
            assertEquals(0L, rows.getFirst().recoveryGeneration());
            assertTrue(unknowns.list(kind, new UnknownRecoveryWindow(at.minusSeconds(1), null, null, 1))
                    .isEmpty());
            assertTrue(unknowns.list(kind, new UnknownRecoveryWindow(at, at, fixture.refundId(), 1))
                    .isEmpty());
            return true;
        });
        assertTableCounts(fixture, 0L, 0L, 0L, 0L);
        assertCursor(fixture, false);
        assertTaskStillRunning(fixture, oldClaim);
        assertEquals(1L, nativeTaskCount(fixture));
        assertPublishedEvents(fixture, List.of(RefundState.PROCESSING), null, null);

        reclaim(fixture, oldClaim);
        verify(remote.channels, times(2)).canRefund(fixture.prepared());
        verifySubmitOnce(fixture);
        verifyRecoverOnce(fixture);
        verify(remote.channels, never()).queryRefund(any());

        var events = List.of(RefundState.PROCESSING, RefundState.SUCCEEDED);
        assertSuccessAndReplay(db, fixture, querySuccess, events);
        assertStoredChannelTransactionNo(fixture, firstSuccess.channelRefundTransactionNo());
        verify(remote.channels, times(2)).canRefund(fixture.prepared());
        verifySubmitOnce(fixture);
        verifyRecoverOnce(fixture);
        verify(remote.channels, never()).queryRefund(any());
    }

    @Test
    void concurrentSuccessNoticeAndClosedQueryKeepTheHoldUntilSuccessIsConfirmed() throws Exception {
        var fixture = seed();
        var prepared = fixture.prepared();
        transactions.writeLocal(() -> {
            var execution = executions.lock(fixture.refundId());
            executions.update(execution, execution.refund().beginSubmission(), fixture.now(), null, null);
            return true;
        });
        String reference = id("refund-txn");
        var notice = new VerifiedChannelRefundNotification(prepared, "notice", reference, "SUCCESS", SOURCE_DIGEST);
        var closed = new RefundObservation(
                fixture.refundId(),
                prepared.original(),
                prepared.channelRefundNo(),
                prepared.originalChannelTransactionNo(),
                ChannelRefundOutcome.Kind.FAILED_WITH_NO_REFUND,
                prepared.amount(),
                reference,
                null,
                RefundObservation.Source.QUERY_RESPONSE,
                "closed",
                SOURCE_DIGEST,
                null);
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var callback = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return resultService.rememberWechatNotice(notice);
            });
            var query = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return resultService.record(closed);
            });
            assertTrue(callback.get(15, TimeUnit.SECONDS));
            var disposition = query.get(15, TimeUnit.SECONDS).disposition();
            assertTrue(disposition == RefundReceiptDisposition.CONFLICT
                    || disposition == RefundReceiptDisposition.IGNORED);
        }
        assertEquals(
                RefundReceiptDisposition.CONFLICT, resultService.record(closed).disposition());
        assertStoredExecution(fixture, RefundState.UNKNOWN, 2L, null, null, null);
        var success = successObservation(
                fixture, RefundObservation.Source.QUERY_RESPONSE, "confirmed", reference, fixture.now());
        assertTableCounts(fixture, 2L, 0L, 1L, 0L);
        assertEquals(APPLIED, resultService.record(success).disposition());
        assertTableCounts(fixture, 3L, 1L, 1L, 0L);
        assertEquals(
                List.of(RefundState.UNKNOWN, RefundState.SUCCEEDED),
                publishedEvents(fixture).stream()
                        .map(event -> event.data().state())
                        .toList());
    }

    private Fixture seed() {
        var now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        var refundId = id("refund");
        var identity = new ChannelPaymentIdentity(
                id("payment"), id("attempt"), PaymentBrand.WECHAT, id("revision"), "a".repeat(64), id("request-no"));
        var refund = RefundOrder.init(
                refundId, id("request"), identity.paymentId(), PaymentAmounts.cnyAmount(1000, "CNY"), id("refund-no"));
        var prepared = new PreparedChannelRefund(
                identity,
                refund.id(),
                refund.channelRefundNo(),
                refund.amount(),
                PaymentAmounts.cnyAmount(4000, "CNY"),
                id("original-txn"));
        var execution = new ChannelRefundExecution(
                id("allocation"),
                id("order"),
                id("merchant"),
                refund,
                prepared,
                now,
                now.minusHours(1),
                null,
                null,
                null);
        transactions.writeLocal(() -> {
            seedSuccessfulPayment(execution);
            executions.insert(execution);
            recovery.register(execution);
            return true;
        });
        var fixture = new Fixture(execution, now);
        assertInitialSeed(fixture);
        return fixture;
    }

    private void seedSuccessfulPayment(ChannelRefundExecution execution) {
        // The refund worker starts from a successful original payment. Seed the durable parent that
        // the refund insert now copies frozen trade location from, without creating unrelated tasks.
        var original = execution.prepared().original();
        var amount = execution.prepared().originalAmount();
        var succeededAt = execution.originalSucceededAt();
        var initiatedAt = succeededAt.minusMinutes(1);
        var terms = FinancialPersistenceFixtures.terms(
                "store", "STORE-01", "Synthetic Store", "MERCHANT-01", "Synthetic Merchant");
        var admission = new AdmittedOrderTermsDTO(
                id("admission"),
                execution.orderId(),
                execution.payeeMerchantId(),
                amount.getCent(),
                amount.getCurrencyValue(),
                "contract",
                1,
                1,
                "snapshot",
                "b".repeat(64),
                terms);
        var payment = new PaymentExecuteCommand(
                original.paymentId(),
                execution.orderId(),
                id("payment-allocation"),
                admission.admissionId(),
                execution.payeeMerchantId(),
                amount.getCent(),
                amount.getCurrencyValue(),
                "a".repeat(64),
                new PaymentChoiceDTO(original.channel(), PaymentMethod.H5),
                null,
                admission,
                "Synthetic original payment",
                BusinessTime.external(initiatedAt.plusMinutes(10)));
        String payload = acceptanceCodec.encode(payment);
        String insert = """
            INSERT INTO payment_order (
                id, created_at, updated_at, order_id, allocation_id, admission_id, payee_merchant_id,
                amount_minor, currency, request_digest, caller_service_id, state, active_attempt_id,
                successful_attempt_id, limit_operation_id, initiated_at, succeeded_at, terminal_evidence_id,
                intent_payload, payload_hash, row_version, store_id, store_code, store_name, merchant_code,
                merchant_name, routing_profile_ref)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'acquire', 'SUCCEEDED', ?, ?, ?, ?, ?, ?, ?, ?, 1,
                ?, ?, ?, ?, ?, ?)
            """;
        int inserted = jdbc.update(
                insert,
                payment.paymentId(),
                initiatedAt,
                succeededAt,
                payment.orderId(),
                payment.allocationId(),
                payment.admissionId(),
                payment.payeeMerchantId(),
                payment.amountMinor(),
                payment.currency(),
                payment.requestDigest(),
                original.attemptId(),
                original.attemptId(),
                id("operation"),
                initiatedAt,
                succeededAt,
                id("evidence"),
                payload,
                acceptanceCodec.checksum(payload),
                terms.storeId(),
                terms.storeCode(),
                terms.storeName(),
                terms.merchantCode(),
                terms.merchantName(),
                terms.routingProfileRef());
        assertEquals(1, inserted);
    }

    private void assertInitialSeed(Fixture fixture) {
        String locationSql = """
            SELECT store_id, store_code, store_name, merchant_code, merchant_name, routing_profile_ref
            FROM payment_refund_order WHERE id=?
            """;
        var location = jdbc.queryForMap(locationSql, fixture.refundId());
        assertEquals(
                Map.of(
                        "store_id", "store",
                        "store_code", "STORE-01",
                        "store_name", "Synthetic Store",
                        "merchant_code", "MERCHANT-01",
                        "merchant_name", "Synthetic Merchant",
                        "routing_profile_ref", "routing-v1"),
                location);
        transactions.readSnapshot(() -> {
            var stored = executions.find(fixture.refundId()).orElseThrow();
            assertEquals(RefundState.INIT, stored.refund().state());
            assertEquals(0L, stored.refund().version());
            assertNull(stored.submissionStartedAt());
            var cursor = cursors.find(fixture.refundId()).orElseThrow();
            assertEquals(0L, cursor.generation());
            assertEquals(fixture.now(), cursor.dueAt());
            assertFalse(cursor.completed());
            var task = tasks.find(RefundRecoveryService.TYPE, fixture.key(0L)).orElseThrow();
            assertEquals(TaskStatus.PENDING, task.status());
            assertEquals(fixture.now(), task.nextExecuteAt());
            return true;
        });
        assertEquals(1L, nativeTaskCount(fixture));
        assertEquals(0, publishedEvents(fixture).size());
    }

    private RefundObservation successObservation(
            Fixture fixture,
            RefundObservation.Source source,
            String receiptKey,
            String channelRefundTransactionNo,
            LocalDateTime succeededAt) {
        var prepared = fixture.prepared();
        return new RefundObservation(
                fixture.refundId(),
                prepared.original(),
                prepared.channelRefundNo(),
                prepared.originalChannelTransactionNo(),
                ChannelRefundOutcome.Kind.SUCCEEDED,
                prepared.amount(),
                channelRefundTransactionNo,
                succeededAt,
                source,
                receiptKey,
                SOURCE_DIGEST,
                null);
    }

    private JdbcTaskRepository.Claim claim(Fixture fixture) {
        var claimed = taskStore.claim(List.of(RefundRecoveryService.TYPE)).orElseThrow();
        assertEquals(RefundRecoveryService.TYPE, claimed.event().taskType());
        assertEquals(fixture.key(0L), claimed.event().bizId());
        return claimed;
    }

    private void handle(JdbcTaskRepository.Claim claimed) {
        transactions.guarded(() -> {
            handler.handle(claimed.event(), () -> taskStore.requireOwner(claimed));
            return true;
        });
    }

    private void reclaim(Fixture fixture, JdbcTaskRepository.Claim oldClaim) {
        PaymentResultPersistenceIT.expireClaim(jdbc, oldClaim, LocalDateTime.now(clock));
        var replacement = claim(fixture);
        assertEquals(oldClaim.event().id(), replacement.event().id());
        assertFalse(taskStore.complete(oldClaim));
        assertTaskStillRunning(fixture, replacement);
        handle(replacement);
        assertTrue(taskStore.complete(replacement));
        assertFalse(taskStore.complete(oldClaim));
    }

    private void assertSuccessAndReplay(
            FixtureSession db, Fixture fixture, RefundObservation success, List<RefundState> eventStates) {
        long version = eventStates.size();
        var receipt = assertCompletedSuccess(
                db, fixture, success, success.source(), success.receiptKey(), version, eventStates);
        assertEquals(new RefundResultApplication(APPLIED, receipt.id()), resultService.record(success));
        var replayed = assertCompletedSuccess(
                db, fixture, success, success.source(), success.receiptKey(), version, eventStates);
        assertEquals(receipt.id(), replayed.id());
    }

    private RefundChannelReceipt assertCompletedSuccess(
            FixtureSession db,
            Fixture fixture,
            RefundObservation success,
            RefundObservation.Source source,
            String receiptKey,
            long version,
            List<RefundState> eventStates) {
        var receipt = receipt(fixture, source, receiptKey);
        assertEquals(APPLIED, receipt.disposition());
        assertStoredExecution(
                fixture,
                RefundState.SUCCEEDED,
                version,
                receipt.id(),
                success.channelRefundTransactionNo(),
                success.succeededAt());
        assertTableCounts(fixture, 1L, 1L, 0L, 0L);
        assertClaimMatches(fixture, success, receipt.id());
        assertCursor(fixture, true);
        assertNoRecoveryTaskOrSuccessor(fixture);
        assertExecutionRow(db, fixture, "SUCCEEDED", version);
        assertPublishedEvents(fixture, eventStates, receipt.id(), success.succeededAt());
        return receipt;
    }

    private void assertPublishedEvents(
            Fixture fixture, List<RefundState> states, String successEvidenceId, LocalDateTime succeededAt) {
        var events = publishedEvents(fixture);
        assertEquals(states.size(), events.size());
        for (int index = 0; index < states.size(); index++) {
            var state = states.get(index);
            assertEvent(
                    events.get(index),
                    fixture,
                    state,
                    index + 1L,
                    state == RefundState.SUCCEEDED ? successEvidenceId : null,
                    state == RefundState.SUCCEEDED ? succeededAt : null);
        }
        assertEquals(
                (long) states.size(),
                events.stream().map(PublishedEvent::bizId).distinct().count());
    }

    private void assertStoredChannelTransactionNo(Fixture fixture, String expected) {
        transactions.readSnapshot(() -> {
            assertEquals(
                    expected, executions.find(fixture.refundId()).orElseThrow().channelRefundTransactionNo());
            return true;
        });
    }

    private void verifySubmitOnce(Fixture fixture) {
        verify(remote.channels, times(1)).submitRefund(any());
        verify(remote.channels, times(1)).submitRefund(fixture.prepared());
    }

    private void verifyRecoverOnce(Fixture fixture) {
        verify(remote.channels, times(1)).recoverRefund(any());
        verify(remote.channels, times(1)).recoverRefund(fixture.prepared());
    }

    private RefundChannelReceipt receipt(Fixture fixture, RefundObservation.Source source, String receiptKey) {
        return transactions.readSnapshot(
                () -> results.receipt(fixture.refundId(), source, receiptKey).orElseThrow());
    }

    private void assertStoredExecution(
            Fixture fixture,
            RefundState state,
            long version,
            String evidenceId,
            String channelTransactionNo,
            LocalDateTime succeededAt) {
        transactions.readSnapshot(() -> {
            var stored = executions.find(fixture.refundId()).orElseThrow();
            var refund = stored.refund();
            assertEquals(state, refund.state());
            assertEquals(version, refund.version());
            assertEquals(evidenceId, refund.terminalEvidenceId());
            assertEquals(fixture.execution().allocationId(), stored.allocationId());
            assertEquals(fixture.execution().orderId(), stored.orderId());
            assertEquals(fixture.execution().payeeMerchantId(), stored.payeeMerchantId());
            assertEquals(fixture.execution().prepared(), stored.prepared());
            assertEquals(fixture.prepared().original(), stored.prepared().original());
            assertEquals(fixture.prepared().refundId(), stored.prepared().refundId());
            assertEquals(fixture.prepared().channelRefundNo(), stored.prepared().channelRefundNo());
            assertEquals(
                    fixture.prepared().originalChannelTransactionNo(),
                    stored.prepared().originalChannelTransactionNo());
            assertEquals(fixture.prepared().amount(), stored.prepared().amount());
            assertEquals(fixture.prepared().originalAmount(), stored.prepared().originalAmount());
            assertEquals(fixture.refundId(), refund.id());
            assertEquals(fixture.execution().refund().refundRequestId(), refund.refundRequestId());
            assertEquals(fixture.execution().refund().paymentId(), refund.paymentId());
            assertEquals(fixture.execution().refund().amount(), refund.amount());
            assertEquals(fixture.execution().refund().channelRefundNo(), refund.channelRefundNo());
            assertEquals(fixture.now(), stored.createdAt());
            assertEquals(fixture.now(), stored.submissionStartedAt());
            assertEquals(channelTransactionNo, stored.channelRefundTransactionNo());
            assertEquals(succeededAt, stored.succeededAt());
            return true;
        });
    }

    private void assertClaimMatches(Fixture fixture, RefundObservation success, String receiptId) {
        transactions.readSnapshot(() -> {
            var claim = results.claim(fixture.refundId()).orElseThrow();
            assertEquals(receiptId, claim.receiptId());
            assertEquals(fixture.refundId(), claim.refundId());
            assertEquals(success.original(), claim.original());
            assertEquals(success.channelRefundNo(), claim.channelRefundNo());
            assertEquals(success.originalChannelTransactionNo(), claim.originalChannelTransactionNo());
            assertEquals(success.amount(), claim.amount());
            assertEquals(success.channelRefundTransactionNo(), claim.channelRefundTransactionNo());
            assertEquals(success.succeededAt(), claim.succeededAt());
            return true;
        });
    }

    private void assertCursor(Fixture fixture, boolean completed) {
        transactions.readSnapshot(() -> {
            var cursor = cursors.find(fixture.refundId()).orElseThrow();
            assertEquals(0L, cursor.generation());
            assertEquals(fixture.now(), cursor.dueAt());
            assertEquals(completed, cursor.completed());
            return true;
        });
    }

    private void assertTaskStillRunning(Fixture fixture, JdbcTaskRepository.Claim oldClaim) {
        transactions.readSnapshot(() -> {
            TaskExecution task =
                    tasks.find(RefundRecoveryService.TYPE, fixture.key(0L)).orElseThrow();
            assertEquals(oldClaim.event().id(), task.id());
            assertEquals(TaskStatus.RUNNING, task.status());
            assertEquals(oldClaim.event().attempts(), task.attempts());
            assertNotNull(task.leaseUntil());
            return true;
        });
    }

    private void assertNoRecoveryTaskOrSuccessor(Fixture fixture) {
        transactions.readSnapshot(() -> {
            assertTrue(tasks.find(RefundRecoveryService.TYPE, fixture.key(0L)).isEmpty());
            assertTrue(tasks.find(RefundRecoveryService.TYPE, fixture.key(1L)).isEmpty());
            return true;
        });
        assertEquals(0L, nativeTaskCount(fixture));
    }

    private void assertExecutionRow(FixtureSession db, Fixture fixture, String state, long version) {
        transactions.readSnapshot(() -> {
            var row = RowKey.of("payment_refund_order", "id", fixture.refundId());
            var rows = db.assertNow();
            rows.expect(row, "state", state);
            rows.expect(row, "row_version", version);
            return true;
        });
    }

    private void assertTableCounts(Fixture fixture, long receipts, long claims, long anomalies, long acceptances) {
        assertEquals(
                receipts,
                transactions.readSnapshot(() -> jdbc.queryForObject(
                        "SELECT COUNT(*) FROM payment_refund_channel_receipt WHERE refund_id = ?",
                        Long.class,
                        fixture.refundId())));
        assertEquals(
                claims,
                transactions.readSnapshot(() -> jdbc.queryForObject(
                        "SELECT COUNT(*) FROM payment_refund_transaction_claim WHERE refund_id = ?",
                        Long.class,
                        fixture.refundId())));
        assertEquals(
                anomalies,
                transactions.readSnapshot(() -> jdbc.queryForObject(
                        "SELECT COUNT(*) FROM payment_refund_result_anomaly WHERE refund_id = ?",
                        Long.class,
                        fixture.refundId())));
        assertEquals(
                acceptances,
                transactions.readSnapshot(() -> jdbc.queryForObject(
                        "SELECT COUNT(*) FROM payment_refund_acceptance_evidence WHERE id = ?",
                        Long.class,
                        fixture.refundId())));
    }

    private long nativeTaskCount(Fixture fixture) {
        return transactions.readSnapshot(() -> jdbc.queryForObject(
                "SELECT COUNT(*) FROM loadup_task WHERE task_type = ? AND biz_id LIKE ?",
                Long.class,
                RefundRecoveryService.TYPE,
                fixture.refundId() + ".%"));
    }

    private List<PublishedEvent> publishedEvents(Fixture fixture) {
        return transactions.readSnapshot(() -> {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT biz_id, payload FROM loadup_task WHERE task_type = ? AND biz_id LIKE ? ORDER BY biz_id",
                    RefundExecutionEvents.TYPE,
                    fixture.refundId() + ".%");
            return rows.stream()
                    .map(row -> new PublishedEvent(
                            (String) row.get("biz_id"),
                            JsonUtil.fromJson((String) row.get("payload"), ChannelRefundExecutionDTO.class)))
                    .toList();
        });
    }

    private void assertEvent(
            PublishedEvent event,
            Fixture fixture,
            RefundState state,
            long version,
            String evidenceId,
            LocalDateTime succeededAt) {
        assertEquals(fixture.refundId() + "." + version, event.bizId());
        var data = event.data();
        assertEquals(fixture.refundId(), data.executionId());
        assertEquals(fixture.execution().allocationId(), data.refundAllocationId());
        assertEquals(fixture.execution().refund().refundRequestId(), data.refundRequestId());
        assertEquals(fixture.execution().orderId(), data.orderId());
        assertEquals(fixture.execution().refund().paymentId(), data.paymentId());
        assertEquals(fixture.execution().payeeMerchantId(), data.payeeMerchantId());
        assertEquals(fixture.execution().refund().amount().getCent(), data.amountMinor());
        assertEquals(fixture.execution().refund().amount().getCurrencyValue(), data.currency());
        assertEquals(state, data.state());
        assertEquals(version, data.version());
        assertEquals(evidenceId, data.evidenceId());
        if (succeededAt == null) {
            assertNull(data.succeededAt());
        } else {
            assertNotNull(data.succeededAt());
            assertEquals(
                    BusinessTime.external(succeededAt).toInstant(),
                    data.succeededAt().toInstant());
        }
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    private record Fixture(ChannelRefundExecution execution, LocalDateTime now) {
        String refundId() {
            return execution.refund().id();
        }

        PreparedChannelRefund prepared() {
            return execution.prepared();
        }

        String key(long generation) {
            return new RefundRecoveryKey(refundId(), generation).bizId();
        }
    }

    private record PublishedEvent(String bizId, ChannelRefundExecutionDTO data) {}

    static class RemoteChannel {
        final PaymentChannelGateway channels = mock(PaymentChannelGateway.class);
    }

    static class FaultInjectingRefundResultGateway extends RefundResultGatewayImpl {
        private boolean failOnce;

        public FaultInjectingRefundResultGateway(
                NamedParameterJdbcTemplate jdbc, RefundResultStorageConverter converter, Clock databaseClock) {
            super(jdbc, converter, databaseClock);
        }

        void failOnceOnReceiptInsert() {
            failOnce = true;
        }

        void resetFault() {
            failOnce = false;
        }

        @Override
        public void insertReceipt(RefundChannelReceipt receipt) {
            super.insertReceipt(receipt);
            if (failOnce) {
                failOnce = false;
                throw new ReceiptInsertFault();
            }
        }
    }

    static final class ReceiptInsertFault extends RuntimeException {
        ReceiptInsertFault() {
            super("injected failure after receipt insert");
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = PersistenceExceptionTranslationAutoConfiguration.class)
    @ComponentScan(basePackageClasses = {RefundResultStorageConverter.class, RefundExecutionConverter.class})
    @Import({
        UnknownRecoveryReaderImpl.class,
        ChannelRefundExecutionGatewayImpl.class,
        FaultInjectingRefundResultGateway.class,
        RefundRecoveryGatewayImpl.class,
        RefundAcceptanceGatewayImpl.class,
        RefundResultCodecImpl.class,
        PaymentAcceptanceCodecImpl.class,
        PaymentAcceptanceTransactions.class,
        RefundExecutionEvents.class,
        RefundResultService.class,
        RefundExecutionService.class,
        RefundRecoveryService.class,
        RefundRecoveryTaskHandler.class,
        RecoveryPollingConfiguration.class,
        RecoveryExecutionMetrics.class
    })
    static class Application {
        @Bean
        OutboundCallDeadline outboundCallDeadline() {
            return new OutboundCallDeadline() {
                @Override
                public <T> T within(Duration budget, Supplier<T> call) {
                    return call.get();
                }
            };
        }

        @Bean({"paymentClock", "delayedTaskClock"})
        Clock paymentClock() {
            return Clock.fixed(Instant.now().truncatedTo(ChronoUnit.MICROS), ZoneId.systemDefault());
        }

        @Bean
        RemoteChannel remoteChannel() {
            return new RemoteChannel();
        }

        @Bean
        PaymentChannelGateway channels(RemoteChannel remote) {
            return remote.channels;
        }
    }
}
