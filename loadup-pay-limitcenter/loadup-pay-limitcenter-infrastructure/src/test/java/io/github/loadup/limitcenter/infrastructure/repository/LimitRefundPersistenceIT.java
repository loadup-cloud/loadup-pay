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
package io.github.loadup.limitcenter.infrastructure.repository;

import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.commercial.limit.LimitMetric;
import io.github.loadup.contracts.commercial.limit.LimitWindowType;
import io.github.loadup.contracts.commercial.terms.RefundAmountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundCountRestorePolicy;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundFinancialEvidence;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.contracts.payment.limit.LimitRestoreDTO;
import io.github.loadup.contracts.payment.limit.LimitRestoreResult;
import io.github.loadup.limitcenter.app.converter.LimitRefundConverter;
import io.github.loadup.limitcenter.app.security.LimitActor;
import io.github.loadup.limitcenter.app.security.LimitActorProvider;
import io.github.loadup.limitcenter.app.service.LimitRefundService;
import io.github.loadup.limitcenter.app.service.LimitTransactions;
import io.github.loadup.limitcenter.client.command.LimitRefundRestoreCommand;
import io.github.loadup.limitcenter.domain.gateway.LimitPolicyGateway;
import io.github.loadup.limitcenter.domain.gateway.LimitRefundGateway;
import io.github.loadup.limitcenter.domain.model.ActivatedLimitPolicy;
import io.github.loadup.limitcenter.domain.model.LimitPolicyHead;
import io.github.loadup.limitcenter.domain.model.LimitRefundReceipt;
import io.github.loadup.limitcenter.domain.model.LimitRule;
import io.github.loadup.limitcenter.domain.policy.LimitWindowPolicy;
import io.github.loadup.limitcenter.infrastructure.converter.LimitRefundStorageConverter;
import io.github.loadup.limitcenter.infrastructure.converter.LimitSettlementStorageConverter;
import io.github.loadup.limitcenter.infrastructure.converter.LimitStorageConverter;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.postgresql.PostgreSQLContainer;

class LimitRefundPersistenceIT {
    private static final String OPERATION = "operation";
    private static final String PAYMENT = "payment";
    private static final String ORDER = "order";
    private static final String MERCHANT = "merchant";
    private static final String POLICY = "policy";
    private static final String RESERVATION = "reservation";
    private static final String ATTEMPT = "attempt";
    private static final String PAYMENT_EVIDENCE_ID = "payment-proof";
    private static final String POLICY_HASH = "a".repeat(64);
    private static final String REQUEST_DIGEST = "b".repeat(64);
    private static final String CONFIRM_DIGEST = "c".repeat(64);
    private static final long PAYMENT_AMOUNT_MINOR = 10_000;
    private static final long PAYMENT_VERSION = 3;
    private static final LocalDateTime INITIATED_AT = LocalDateTime.of(2026, 9, 30, 23, 59);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 23, 12, 0);
    private static final Clock CLOCK =
            Clock.fixed(NOW.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone());
    private static final LimitWindowPolicy WINDOWS = new LimitWindowPolicy();
    private static final List<LimitRule> RULES = List.of(
            new LimitRule(
                    "day-amount",
                    MERCHANT,
                    LimitMetric.AMOUNT,
                    "CNY",
                    LimitWindowType.DAY,
                    DayOfWeek.MONDAY,
                    100_000,
                    true,
                    true),
            new LimitRule(
                    "month-amount",
                    MERCHANT,
                    LimitMetric.AMOUNT,
                    "CNY",
                    LimitWindowType.MONTH,
                    DayOfWeek.MONDAY,
                    100_000,
                    true,
                    true),
            new LimitRule(
                    "life-amount",
                    MERCHANT,
                    LimitMetric.AMOUNT,
                    "CNY",
                    LimitWindowType.LIFETIME,
                    DayOfWeek.MONDAY,
                    100_000,
                    true,
                    true),
            new LimitRule(
                    "month-count",
                    MERCHANT,
                    LimitMetric.PAYMENT_COUNT,
                    "CNY",
                    LimitWindowType.MONTH,
                    DayOfWeek.MONDAY,
                    100_000,
                    true,
                    true));

    @Test
    void restoresCumulativeRefundDeltasAndReplaysOriginalReceiptFromDatabase() {
        try (var database = new PostgreSQLContainer("postgres:19-alpine");
                var context = converterContext();
                var validation = Validation.buildDefaultValidatorFactory()) {
            database.start();
            var fixture = prepare(database, context, validation, gateway -> gateway);

            var partialCommand = command("refund-a", 3_000, 3_000, 1, 1_001);
            var partial = fixture.service.restoreRefund(partialCommand);
            assertEquals(LimitRestoreResult.RESTORED, partial.result());
            assertEquals(3_000, partial.restoredAmountMinor());
            assertFalse(partial.restoredPaymentCount());
            assertEquals(3_000, partial.cumulativePaymentRefundedMinor());
            assertEquals(3_000, partial.verifiedPaymentRefundedMinor());
            assertEquals(1_001, partial.verifiedPaymentRefundVersion());
            assertAcquireAck(partial, partialCommand);
            assertEquals(
                    new ReceiptRow(
                            "acquire",
                            "evidence-refund-a",
                            "evidence-refund-a",
                            3_000,
                            3_000,
                            1_001,
                            "RESTORED",
                            3_000,
                            false),
                    receipt(fixture.jdbc, "refund-a"));
            assertStoredState(fixture.jdbc, 7_000, 8, 1, 7, 3_000, 0);

            var fullCommand = command("refund-c", 5_000, 10_000, 3, 1_003);
            var full = fixture.service.restoreRefund(fullCommand);
            assertEquals(LimitRestoreResult.RESTORED, full.result());
            assertEquals(7_000, full.restoredAmountMinor());
            assertTrue(full.restoredPaymentCount());
            assertEquals(10_000, full.cumulativePaymentRefundedMinor());
            assertEquals(10_000, full.verifiedPaymentRefundedMinor());
            assertEquals(1_003, full.verifiedPaymentRefundVersion());
            assertAcquireAck(full, fullCommand);
            assertEquals(
                    new ReceiptRow(
                            "acquire",
                            "evidence-refund-c",
                            "evidence-refund-c",
                            10_000,
                            10_000,
                            1_003,
                            "RESTORED",
                            7_000,
                            true),
                    receipt(fixture.jdbc, "refund-c"));
            assertStoredState(fixture.jdbc, 0, 9, 0, 8, 10_000, 1);

            var delayedCommand = command("refund-b", 2_000, 5_000, 2, 1_002);
            var delayed = fixture.service.restoreRefund(delayedCommand);
            assertEquals(LimitRestoreResult.NO_ACTION, delayed.result());
            assertEquals(0, delayed.restoredAmountMinor());
            assertFalse(delayed.restoredPaymentCount());
            assertEquals(5_000, delayed.cumulativePaymentRefundedMinor());
            assertEquals(5_000, delayed.verifiedPaymentRefundedMinor());
            assertEquals(1_002, delayed.verifiedPaymentRefundVersion());
            assertAcquireAck(delayed, delayedCommand);
            assertEquals(
                    new ReceiptRow(
                            "acquire",
                            "evidence-refund-b",
                            "evidence-refund-b",
                            5_000,
                            5_000,
                            1_002,
                            "NO_ACTION",
                            0,
                            false),
                    receipt(fixture.jdbc, "refund-b"));
            assertStoredState(fixture.jdbc, 0, 9, 0, 8, 10_000, 1);

            var replayed = fixture.service.restoreRefund(fullCommand);
            assertEquals(full, replayed);
            assertAcquireAck(replayed, fullCommand);
            assertEquals(1, receiptCount(fixture.jdbc, "refund-c"));
            assertEquals(3, receiptCount(fixture.jdbc));
            assertStoredState(fixture.jdbc, 0, 9, 0, 8, 10_000, 1);

            var changedEvidence = command("refund-a", 3_000, 4_000, 1, 1_001);
            assertSame(
                    IDEMPOTENCY_CONFLICT,
                    assertThrows(CommonException.class, () -> fixture.service.restoreRefund(changedEvidence))
                            .getResultCode());
            assertEquals(1, receiptCount(fixture.jdbc, "refund-a"));
            assertEquals(3, receiptCount(fixture.jdbc));
            assertStoredState(fixture.jdbc, 0, 9, 0, 8, 10_000, 1);
        }
    }

    @Test
    void rollsBackBucketsItemsAndReceiptTogetherAndRestoresOnceOnRetry() {
        try (var database = new PostgreSQLContainer("postgres:19-alpine");
                var context = converterContext();
                var validation = Validation.buildDefaultValidatorFactory()) {
            database.start();
            var fixture = prepare(
                    database, context, validation, gateway -> new FailOnceAfterInsertLimitRefundGateway(gateway));

            var command = command("refund-full", 10_000, 10_000, 1, 1_010);
            assertThrows(AfterRefundReceiptInsertException.class, () -> fixture.service.restoreRefund(command));
            assertEquals(0, receiptCount(fixture.jdbc, "refund-full"));
            assertEquals(0, receiptCount(fixture.jdbc));
            assertStoredState(fixture.jdbc, 10_000, 7, 1, 7, 0, 0);

            var restored = fixture.service.restoreRefund(command);
            assertEquals(LimitRestoreResult.RESTORED, restored.result());
            assertEquals(10_000, restored.restoredAmountMinor());
            assertTrue(restored.restoredPaymentCount());
            assertEquals(10_000, restored.cumulativePaymentRefundedMinor());
            assertEquals(10_000, restored.verifiedPaymentRefundedMinor());
            assertEquals(1_010, restored.verifiedPaymentRefundVersion());
            assertAcquireAck(restored, command);
            assertEquals(
                    new ReceiptRow(
                            "acquire",
                            "evidence-refund-full",
                            "evidence-refund-full",
                            10_000,
                            10_000,
                            1_010,
                            "RESTORED",
                            10_000,
                            true),
                    receipt(fixture.jdbc, "refund-full"));
            assertEquals(1, receiptCount(fixture.jdbc, "refund-full"));
            assertStoredState(fixture.jdbc, 0, 8, 0, 8, 10_000, 1);

            var replayed = fixture.service.restoreRefund(command);
            assertEquals(restored, replayed);
            assertAcquireAck(replayed, command);
            assertEquals(1, receiptCount(fixture.jdbc, "refund-full"));
            assertStoredState(fixture.jdbc, 0, 8, 0, 8, 10_000, 1);
        }
    }

    @Test
    void concurrentDuplicateFullRefundDeliveryReturnsSameAckAndRestoresOnce() throws Exception {
        try (var database = new PostgreSQLContainer("postgres:19-alpine");
                var context = converterContext();
                var validation = Validation.buildDefaultValidatorFactory()) {
            database.start();
            var fixture = prepare(
                    database, context, validation, gateway -> new BarrierOnInitialFindLimitRefundGateway(gateway));
            var command = command("refund-concurrent", 10_000, 10_000, 1, 1_011);

            LimitRestoreDTO first;
            LimitRestoreDTO second;
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                Future<LimitRestoreDTO> left = executor.submit(() -> fixture.service.restoreRefund(command));
                Future<LimitRestoreDTO> right = executor.submit(() -> fixture.service.restoreRefund(command));
                first = left.get(10, TimeUnit.SECONDS);
                second = right.get(10, TimeUnit.SECONDS);
            } finally {
                executor.shutdownNow();
            }

            assertEquals(LimitRestoreResult.RESTORED, first.result());
            assertEquals(LimitRestoreResult.RESTORED, second.result());
            assertEquals(first, second);
            assertAcquireAck(first, command);
            assertAcquireAck(second, command);
            assertEquals(10_000, first.restoredAmountMinor());
            assertTrue(first.restoredPaymentCount());
            assertEquals(10_000, first.cumulativePaymentRefundedMinor());
            assertEquals(10_000, first.verifiedPaymentRefundedMinor());
            assertEquals(1_011, first.verifiedPaymentRefundVersion());
            assertEquals(
                    new ReceiptRow(
                            "acquire",
                            "evidence-refund-concurrent",
                            "evidence-refund-concurrent",
                            10_000,
                            10_000,
                            1_011,
                            "RESTORED",
                            10_000,
                            true),
                    receipt(fixture.jdbc, "refund-concurrent"));
            assertEquals(1, receiptCount(fixture.jdbc, "refund-concurrent"));
            assertEquals(1, receiptCount(fixture.jdbc));
            assertStoredState(fixture.jdbc, 0, 8, 0, 8, 10_000, 1);

            var replayed = fixture.service.restoreRefund(command);
            assertEquals(first, replayed);
            assertAcquireAck(replayed, command);
            assertEquals(1, receiptCount(fixture.jdbc));
            assertStoredState(fixture.jdbc, 0, 8, 0, 8, 10_000, 1);
        }
    }

    private static AnnotationConfigApplicationContext converterContext() {
        return new AnnotationConfigApplicationContext(
                LimitRefundConverter.class.getPackageName(), LimitStorageConverter.class.getPackageName());
    }

    private static Fixture prepare(
            PostgreSQLContainer database,
            AnnotationConfigApplicationContext context,
            ValidatorFactory validation,
            UnaryOperator<LimitRefundGateway> decorateReceipts) {
        var dataSource =
                new DriverManagerDataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword());
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration/pay/postgresql/limitcenter")
                .load()
                .migrate();
        var jdbc = new JdbcTemplate(dataSource);
        seed(jdbc);
        var named = new NamedParameterJdbcTemplate(dataSource);
        var storage = context.getBean(LimitStorageConverter.class);
        var refundStorage = context.getBean(LimitRefundStorageConverter.class);
        var settlementStorage = context.getBean(LimitSettlementStorageConverter.class);
        var generated = new AtomicInteger();
        var ids = (IdGenerator) () -> "generated-" + generated.incrementAndGet();
        var reservations = new MerchantLimitGatewayImpl(storage, named, ids, CLOCK);
        var refunds = new LimitRefundGatewayImpl(named, refundStorage, CLOCK);
        var settlements = new LimitSettlementGatewayImpl(named, settlementStorage, CLOCK);
        var policies = policyGateway();
        var actor = new LimitActor("acquire", Set.of("pay:limit:refund:restore"));
        LimitActorProvider actors = () -> actor;
        var transactions =
                new LimitTransactions(actors, validation.getValidator(), new JdbcTransactionManager(dataSource));
        var service = new LimitRefundService(
                transactions,
                reservations,
                policies,
                settlements,
                decorateReceipts.apply(refunds),
                context.getBean(LimitRefundConverter.class),
                ids,
                CLOCK,
                "payment",
                "acquire");
        return new Fixture(jdbc, service);
    }

    private static LimitPolicyGateway policyGateway() {
        var policy = new ActivatedLimitPolicy(
                POLICY,
                1,
                POLICY_HASH,
                MERCHANT,
                RefundAmountRestorePolicy.ORIGINAL_BUCKETS,
                RefundCountRestorePolicy.FULL_PAYMENT_REFUNDED_ONCE,
                RULES,
                INITIATED_AT.minusDays(1));
        var gateway = mock(LimitPolicyGateway.class);
        when(gateway.lockHead(POLICY)).thenReturn(Optional.of(new LimitPolicyHead(POLICY, MERCHANT, 1, 1)));
        when(gateway.findRevision(POLICY, 1)).thenReturn(Optional.of(policy));
        return gateway;
    }

    private static void seed(JdbcTemplate jdbc) {
        var seededAt = INITIATED_AT.minusMinutes(1);
        jdbc.update("""
                INSERT INTO limit_operation_gate (id, created_at, updated_at, deleted, operation_id, payment_id,
                    state, payment_source_version, no_collection_evidence_id, row_version)
                VALUES (?, ?, ?, FALSE, ?, ?, 'OPEN', 0, NULL, 1)
                """, "gate", seededAt, seededAt, OPERATION, PAYMENT);
        jdbc.update(
                """
                INSERT INTO limit_reservation (id, created_at, updated_at, deleted, operation_id, payment_id,
                    order_id, payee_merchant_id, amount_minor, currency, policy_id, policy_version, policy_hash,
                    request_digest, caller_service_id, initiated_at, state, reserve_expires_at, active_attempt_id,
                    execution_epoch, payment_source_version, row_version)
                VALUES (?, ?, ?, FALSE, ?, ?, ?, ?, ?, 'CNY', ?, 1, ?, ?, 'payment', ?, 'CONFIRMED', ?, ?, 1, ?, 3)
                """,
                RESERVATION,
                seededAt,
                seededAt,
                OPERATION,
                PAYMENT,
                ORDER,
                MERCHANT,
                PAYMENT_AMOUNT_MINOR,
                POLICY,
                POLICY_HASH,
                REQUEST_DIGEST,
                INITIATED_AT,
                INITIATED_AT.plusMinutes(2),
                ATTEMPT,
                PAYMENT_VERSION);
        jdbc.update(
                """
                INSERT INTO limit_settlement_receipt (id, created_at, updated_at, deleted, operation_id, payment_id,
                    kind, business_event_id, request_digest, payment_version, evidence_id)
                VALUES (?, ?, ?, FALSE, ?, ?, 'CONFIRM', ?, ?, ?, ?)
                """,
                "confirmation",
                seededAt,
                seededAt,
                OPERATION,
                PAYMENT,
                "payment-event",
                CONFIRM_DIGEST,
                PAYMENT_VERSION,
                PAYMENT_EVIDENCE_ID);
        for (var rule : RULES) {
            var bounds = WINDOWS.at(rule.window(), INITIATED_AT, rule.weekStart());
            long quantity = rule.metric() == LimitMetric.AMOUNT ? PAYMENT_AMOUNT_MINOR : 1;
            String bucketId = bucketId(rule);
            jdbc.update(
                    """
                    INSERT INTO limit_bucket (id, created_at, updated_at, deleted, rule_scope_id, merchant_id, metric,
                        currency, window_type, window_start, window_end, used_value, held_value, row_version)
                    VALUES (?, ?, ?, FALSE, ?, ?, ?, 'CNY', ?, ?, ?, ?, 0, 7)
                    """,
                    bucketId,
                    seededAt,
                    seededAt,
                    rule.ruleScopeId(),
                    rule.merchantId(),
                    rule.metric().name(),
                    rule.window().name(),
                    bounds.start(),
                    bounds.end(),
                    quantity);
            jdbc.update(
                    """
                    INSERT INTO limit_reservation_item (id, created_at, updated_at, deleted, reservation_id, bucket_id,
                        reserved_value, consumed_value, restored_value)
                    VALUES (?, ?, ?, FALSE, ?, ?, ?, ?, 0)
                    """, "item-" + rule.ruleScopeId(), seededAt, seededAt, RESERVATION, bucketId, quantity, quantity);
        }
    }

    private static LimitRefundRestoreCommand command(
            String refundId, long amountMinor, long cumulativeMinor, long refundVersion, long paymentRefundVersion) {
        var payment = new PaymentFinancialEvidence(
                1,
                PAYMENT,
                ORDER,
                "allocation",
                OPERATION,
                MERCHANT,
                PAYMENT_AMOUNT_MINOR,
                "CNY",
                PaymentState.SUCCEEDED,
                PAYMENT_VERSION,
                PAYMENT_EVIDENCE_ID,
                ATTEMPT,
                BusinessTime.external(INITIATED_AT),
                BusinessTime.external(INITIATED_AT.plusSeconds(1)),
                false);
        var evidence = new RefundFinancialEvidence(
                1,
                refundId,
                "request-" + refundId,
                refundVersion,
                "evidence-" + refundId,
                amountMinor,
                cumulativeMinor,
                paymentRefundVersion,
                BusinessTime.external(NOW),
                payment);
        var captured = JsonUtil.fromJson(JsonUtil.toJson(evidence), RefundFinancialEvidence.class);
        var capturedPayment = captured.payment();
        return new LimitRefundRestoreCommand(
                capturedPayment.operationId(),
                capturedPayment.paymentId(),
                captured.refundId(),
                captured.refundVersion(),
                captured.refundEvidenceId(),
                captured.amountMinor(),
                captured.cumulativePaymentRefundedMinor(),
                capturedPayment.currency(),
                captured.refundEvidenceId(),
                captured);
    }

    private static void assertAcquireAck(LimitRestoreDTO ack, LimitRefundRestoreCommand command) {
        assertEquals(command.operationId(), ack.operationId());
        assertEquals(command.paymentId(), ack.paymentId());
        assertEquals(command.refundId(), ack.refundId());
        assertEquals(command.refundVersion(), ack.refundVersion());
        assertEquals(command.businessEventId(), ack.businessEventId());
        assertEquals(command.refundEvidenceId(), ack.refundEvidenceId());
        assertEquals(command.cumulativePaymentRefundedMinor(), ack.cumulativePaymentRefundedMinor());
        assertTrue(ack.verifiedPaymentRefundVersion()
                >= command.financialEvidence().paymentRefundVersion());
    }

    private static void assertStoredState(
            JdbcTemplate jdbc,
            long amountUsed,
            long amountVersion,
            long countUsed,
            long countVersion,
            long amountRestored,
            long countRestored) {
        for (var rule : RULES) {
            boolean amount = rule.metric() == LimitMetric.AMOUNT;
            assertEquals(
                    new BucketRow(amount ? amountUsed : countUsed, 0, amount ? amountVersion : countVersion),
                    bucket(jdbc, rule),
                    "bucket " + rule.ruleScopeId());
            assertEquals(
                    new ItemRow(
                            amount ? PAYMENT_AMOUNT_MINOR : 1,
                            amount ? PAYMENT_AMOUNT_MINOR : 1,
                            amount ? amountRestored : countRestored),
                    item(jdbc, rule),
                    "item " + rule.ruleScopeId());
        }
    }

    private static BucketRow bucket(JdbcTemplate jdbc, LimitRule rule) {
        var bounds = WINDOWS.at(rule.window(), INITIATED_AT, rule.weekStart());
        return jdbc.queryForObject(
                """
                SELECT used_value, held_value, row_version
                FROM limit_bucket
                WHERE deleted = FALSE AND rule_scope_id = ? AND merchant_id = ? AND metric = ? AND currency = ?
                    AND window_type = ? AND window_start = ? AND window_end = ?
                """,
                (rs, rowNumber) ->
                        new BucketRow(rs.getLong("used_value"), rs.getLong("held_value"), rs.getLong("row_version")),
                rule.ruleScopeId(),
                rule.merchantId(),
                rule.metric().name(),
                rule.currency(),
                rule.window().name(),
                bounds.start(),
                bounds.end());
    }

    private static ItemRow item(JdbcTemplate jdbc, LimitRule rule) {
        return jdbc.queryForObject(
                """
                SELECT reserved_value, consumed_value, restored_value
                FROM limit_reservation_item
                WHERE deleted = FALSE AND reservation_id = ? AND bucket_id = ?
                """,
                (rs, rowNumber) -> new ItemRow(
                        rs.getLong("reserved_value"), rs.getLong("consumed_value"), rs.getLong("restored_value")),
                RESERVATION,
                bucketId(rule));
    }

    private static ReceiptRow receipt(JdbcTemplate jdbc, String refundId) {
        return jdbc.queryForObject(
                """
                SELECT caller_service_id, business_event_id, refund_evidence_id,
                    cumulative_payment_refunded_minor, verified_payment_refunded_minor,
                    verified_payment_refund_version, result, restored_amount_minor, restored_payment_count
                FROM limit_refund_receipt
                WHERE deleted = FALSE AND refund_id = ?
                """,
                (rs, rowNumber) -> new ReceiptRow(
                        rs.getString("caller_service_id"),
                        rs.getString("business_event_id"),
                        rs.getString("refund_evidence_id"),
                        rs.getLong("cumulative_payment_refunded_minor"),
                        rs.getLong("verified_payment_refunded_minor"),
                        rs.getLong("verified_payment_refund_version"),
                        rs.getString("result"),
                        rs.getLong("restored_amount_minor"),
                        rs.getBoolean("restored_payment_count")),
                refundId);
    }

    private static int receiptCount(JdbcTemplate jdbc) {
        Integer count =
                jdbc.queryForObject("SELECT COUNT(*) FROM limit_refund_receipt WHERE deleted = FALSE", Integer.class);
        return count == null ? 0 : count;
    }

    private static int receiptCount(JdbcTemplate jdbc, String refundId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM limit_refund_receipt WHERE deleted = FALSE AND refund_id = ?",
                Integer.class,
                refundId);
        return count == null ? 0 : count;
    }

    private static String bucketId(LimitRule rule) {
        return "bucket-" + rule.ruleScopeId();
    }

    private record Fixture(JdbcTemplate jdbc, LimitRefundService service) {}

    private record BucketRow(long used, long held, long version) {}

    private record ItemRow(long reserved, long consumed, long restored) {}

    private record ReceiptRow(
            String callerServiceId,
            String businessEventId,
            String refundEvidenceId,
            long cumulativePaymentRefundedMinor,
            long verifiedPaymentRefundedMinor,
            long verifiedPaymentRefundedVersion,
            String result,
            long restoredAmountMinor,
            boolean restoredPaymentCount) {}

    private static final class BarrierOnInitialFindLimitRefundGateway implements LimitRefundGateway {
        private final LimitRefundGateway delegate;
        private final CyclicBarrier barrier = new CyclicBarrier(2);
        private final AtomicInteger outsideMisses = new AtomicInteger();

        private BarrierOnInitialFindLimitRefundGateway(LimitRefundGateway delegate) {
            this.delegate = delegate;
        }

        @Override
        public Optional<LimitRefundReceipt> find(String refundId) {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                return delegate.find(refundId);
            }
            var found = delegate.find(refundId);
            if (found.isEmpty() && outsideMisses.incrementAndGet() <= 2) {
                awaitBarrier();
            }
            return found;
        }

        private void awaitBarrier() {
            try {
                barrier.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            } catch (BrokenBarrierException | TimeoutException exception) {
                throw new IllegalStateException(exception);
            }
        }

        @Override
        public void insert(LimitRefundReceipt value) {
            delegate.insert(value);
        }
    }

    private static final class FailOnceAfterInsertLimitRefundGateway implements LimitRefundGateway {
        private final LimitRefundGateway delegate;
        private final AtomicBoolean failNextInsert = new AtomicBoolean(true);

        private FailOnceAfterInsertLimitRefundGateway(LimitRefundGateway delegate) {
            this.delegate = delegate;
        }

        @Override
        public Optional<LimitRefundReceipt> find(String refundId) {
            return delegate.find(refundId);
        }

        @Override
        public void insert(LimitRefundReceipt value) {
            delegate.insert(value);
            if (failNextInsert.compareAndSet(true, false)) {
                throw new AfterRefundReceiptInsertException();
            }
        }
    }

    private static final class AfterRefundReceiptInsertException extends RuntimeException {}
}
