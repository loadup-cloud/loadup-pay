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
package io.github.loadup.realtime.infrastructure.repository;

import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.SOURCE_CONFLICT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.testcontainers.annotation.ContainerType;
import io.github.loadup.components.testcontainers.annotation.EnableTestContainers;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.event.acquire.OrderSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.realtime.app.converter.TradeProjectionConverter;
import io.github.loadup.realtime.app.security.RealtimeActor;
import io.github.loadup.realtime.app.security.RealtimeActorProvider;
import io.github.loadup.realtime.app.service.RealtimeTransactions;
import io.github.loadup.realtime.app.service.TradeProjectionService;
import io.github.loadup.realtime.client.dto.ProjectionAckDTO;
import io.github.loadup.realtime.domain.gateway.TradeProjectionGateway;
import io.github.loadup.realtime.domain.gateway.TradeQueryGateway;
import io.github.loadup.realtime.domain.model.ProjectionReceipt;
import io.github.loadup.realtime.domain.model.TradePageFilter;
import io.github.loadup.realtime.infrastructure.codec.TradeProjectionCodecImpl;
import io.github.loadup.realtime.infrastructure.converter.TradeStorageConverter;
import io.github.loadup.testify.fixture.FixtureSession;
import io.github.loadup.testify.fixture.RowKey;
import io.github.loadup.testify.starter.TestifyTest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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
import tools.jackson.databind.json.JsonMapper;

/** Actual projection and receipt persistence; no transport, storage or transaction substitutes. */
@TestifyTest(classes = ProjectionPersistenceIT.Application.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnableTestContainers(value = ContainerType.POSTGRESQL, reuse = false)
@ExtendWith(DatabaseResetExtension.class)
class ProjectionPersistenceIT {
    private static final LocalDateTime AT = LocalDateTime.of(2026, 10, 27, 12, 0);
    private final TradeProjectionService service;
    private final RealtimeTransactions transactions;
    private final Actors actors;
    private final FaultingReceipts receipts;
    private final TradeProjectionGateway projections;
    private final TradeQueryGateway queries;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    @Autowired
    ProjectionPersistenceIT(
            TradeProjectionService service,
            RealtimeTransactions transactions,
            Actors actors,
            FaultingReceipts receipts,
            TradeProjectionGateway projections,
            TradeQueryGateway queries,
            JdbcTemplate jdbc,
            JsonMapper json) {
        this.service = service;
        this.transactions = transactions;
        this.actors = actors;
        this.receipts = receipts;
        this.projections = projections;
        this.queries = queries;
        this.jdbc = jdbc;
        this.json = json;
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void concurrentOriginalDeliveryHasOneProjectionAndOneOriginalReceipt(Kind kind, FixtureSession db)
            throws Exception {
        var fixture = new Fixture(kind);
        var results = race(() -> apply(fixture, "original", 1L, false), () -> apply(fixture, "original", 1L, false));
        assertNull(results.getFirst().failure());
        assertNull(results.getLast().failure());
        assertEquals(results.getFirst().ack(), results.getLast().ack());
        assertEquals("APPLIED", results.getFirst().ack().disposition());
        assertCounts(fixture, 1, 1);
        assertVersion(fixture, 1L, db);
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void sameVersionWithDifferentFactsCannotCreateAReceiptOrOverwriteTheProjection(Kind kind) {
        var fixture = new Fixture(kind);
        apply(fixture, "original", 2L, false);
        var before = row(fixture);
        var conflict = assertThrows(CommonException.class, () -> apply(fixture, "changed", 2L, true));
        assertEquals(SOURCE_CONFLICT.getCode(), conflict.getResultCode().getCode());
        assertEquals(before, row(fixture));
        assertCounts(fixture, 1, 1);
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void conflictingConcurrentFirstSnapshotsHaveOnlyOneWinner(Kind kind, FixtureSession db) throws Exception {
        var fixture = new Fixture(kind);
        var results = race(() -> apply(fixture, "first", 1L, false), () -> apply(fixture, "second", 1L, true));
        assertEquals(1L, results.stream().filter(value -> value.ack() != null).count());
        assertEquals(
                1L,
                results.stream()
                        .filter(value -> SOURCE_CONFLICT.getCode().equals(value.failure()))
                        .count());
        assertCounts(fixture, 1, 1);
        assertVersion(fixture, 1L, db);
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void outOfOrderConcurrentVersionsConvergeToTheNewestFacts(Kind kind, FixtureSession db) throws Exception {
        var fixture = new Fixture(kind);
        apply(fixture, "base", 1L, false);
        var results = race(() -> apply(fixture, "older", 2L, false), () -> apply(fixture, "newer", 3L, true));
        for (var result : results) {
            assertNull(result.failure());
        }
        assertEquals("APPLIED", results.getLast().ack().disposition());
        assertEquals(3L, results.getLast().ack().projectedVersion());
        var latest = row(fixture);
        var payload = (String) latest.get("payload");
        switch (kind) {
            case ORDER ->
                assertEquals(
                        200L,
                        json.readValue(payload, OrderSnapshotEventDTO.class).paidAmountMinor());
            case PAYMENT ->
                assertEquals(
                        PaymentState.UNKNOWN,
                        json.readValue(payload, PaymentSnapshotEventDTO.class).state());
            case REFUND ->
                assertEquals(
                        RefundState.UNKNOWN,
                        json.readValue(payload, RefundSnapshotEventDTO.class).state());
            case SUMMARY ->
                assertEquals(
                        200L,
                        json.readValue(payload, OrderRefundSummaryEventDTO.class)
                                .refundReservedMinor());
            case REFUND_REQUEST ->
                assertEquals(
                        200L,
                        json.readValue(payload, RefundRequestSnapshotDTO.class).succeededMinor());
        }
        var stale = apply(fixture, "late", 1L, false);
        assertEquals("STALE", stale.disposition());
        assertEquals(3L, stale.projectedVersion());
        assertEquals(latest, row(fixture));
        assertCounts(fixture, 1, 4);
        assertVersion(fixture, 3L, db);

        var replayedOlder = apply(fixture, "older", 2L, false);
        var replayedNewer = apply(fixture, "newer", 3L, true);
        assertEquals(results.getFirst().ack(), replayedOlder);
        assertEquals(results.getLast().ack(), replayedNewer);
        assertEquals(latest, row(fixture));
        assertCounts(fixture, 1, 4);
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void receiptFailureRollsBackProjectionAndLostAcknowledgementReplaysOriginalReceipt(Kind kind) {
        var fixture = new Fixture(kind);
        receipts.failAfterInsert.set(true);
        try {
            assertThrows(IllegalStateException.class, () -> apply(fixture, "original", 1L, false));
        } finally {
            receipts.failAfterInsert.set(false);
        }
        assertCounts(fixture, 0, 0);

        var committed = apply(fixture, "original", 1L, false);
        var before = row(fixture);
        // Discarding an ACK at the transport boundary cannot erase its committed receipt.
        assertEquals(committed, apply(fixture, "original", 1L, false));
        var duplicate = apply(fixture, "another-delivery", 1L, false);
        assertEquals("DUPLICATE", duplicate.disposition());
        var conflict = assertThrows(CommonException.class, () -> apply(fixture, "original", 1L, true));
        assertEquals(IDEMPOTENCY_CONFLICT.getCode(), conflict.getResultCode().getCode());
        assertEquals(before, row(fixture));
        assertCounts(fixture, 1, 2);
    }

    @Test
    void paymentLifecycleStartsAtVersionZeroAndLateInitCannotReopenTheSucceededProjection() {
        var fixture = new Fixture(Kind.PAYMENT);
        var states = List.of(
                PaymentState.INIT,
                PaymentState.PROCESSING,
                PaymentState.UNKNOWN,
                PaymentState.CLOSING,
                PaymentState.SUCCEEDED);
        for (int version = 0; version < states.size(); version++) {
            var ack = lifecycle(fixture, "state-" + version, version, states.get(version));
            assertEquals("APPLIED", ack.disposition());
            assertEquals(version, ack.projectedVersion());
            var data = json.readValue((String) row(fixture).get("payload"), PaymentSnapshotEventDTO.class);
            assertEquals(states.get(version), data.state());
            assertEquals(version, data.sourceVersion());
            if (version == 0) {
                assertNull(data.channel());
                assertNull(data.accessMode());
            } else {
                assertEquals(PaymentBrand.WECHAT, data.channel());
                assertEquals(AccessMode.DIRECT, data.accessMode());
            }
        }
        var latest = row(fixture);
        assertEquals(
                "STALE", lifecycle(fixture, "late-init", 0L, PaymentState.INIT).disposition());
        assertEquals(
                "DUPLICATE",
                lifecycle(fixture, "duplicate-final", 4L, PaymentState.SUCCEEDED)
                        .disposition());
        assertEquals(latest, row(fixture));
        var reopen = assertThrows(
                CommonException.class, () -> lifecycle(fixture, "illegal-reopen", 5L, PaymentState.UNKNOWN));
        assertEquals(SOURCE_CONFLICT.getCode(), reopen.getResultCode().getCode());
        assertCounts(fixture, 1L, 7L);
        transactions.readSnapshot(() -> {
            assertEquals(
                    0L,
                    jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM realtime_trade_order_projection WHERE order_id = ?",
                                    Long.class,
                                    "order")
                            .longValue());
            return true;
        });
    }

    @Test
    void refundRequestIdentityIsGlobalWhileMerchantQueriesStayIsolated() {
        var fixture = new Fixture(Kind.REFUND_REQUEST);
        apply(fixture, "original", 1L, false);
        var before = row(fixture);
        var otherMerchant = new Fixture(Kind.REFUND_REQUEST, fixture.aggregate, "another-merchant");
        var conflict =
                assertThrows(CommonException.class, () -> apply(otherMerchant, "same-id-other-merchant", 1L, false));
        assertEquals(SOURCE_CONFLICT.getCode(), conflict.getResultCode().getCode());
        assertEquals(before, row(fixture));
        assertCounts(fixture, 1, 1);
        transactions.readSnapshot(() -> {
            assertTrue(queries.findRefundRequest("merchant", fixture.aggregate, null)
                    .isPresent());
            assertTrue(queries.findRefundRequest("another-merchant", fixture.aggregate, null)
                    .isEmpty());
            assertTrue(queries.findRefundRequest(null, fixture.aggregate, null).isPresent());
            return true;
        });
    }

    @Test
    void storeFiltersCoverChildrenDeliveredBeforeAndAfterOrder() {
        apply(new Fixture(Kind.PAYMENT), "pay-early", 1, false);
        apply(new Fixture(Kind.REFUND_REQUEST), "request-early", 1, false);
        apply(new Fixture(Kind.ORDER, "order", "merchant"), "order-location", 1, false);
        apply(new Fixture(Kind.REFUND), "refund-late", 1, false);
        apply(new Fixture(Kind.SUMMARY, "order", "merchant"), "summary-late", 1, false);
        transactions.readSnapshot(() -> {
            var filter = new TradePageFilter(
                    "merchant", null, null, null, null, null, null, 1, 20, "store-a", "M001", "Shang");
            assertEquals(1, queries.orders(filter).total());
            assertEquals(1, queries.payments(filter).total());
            assertEquals(1, queries.refunds(filter).total());
            assertEquals(
                    "S001",
                    queries.locations("merchant", Set.of("order")).get("order").storeCode());
            assertTrue(queries.locations("other", Set.of("order")).isEmpty());
            var other =
                    new TradePageFilter("merchant", null, null, null, null, null, null, 1, 20, "store-b", null, null);
            assertTrue(queries.orders(other).records().isEmpty());
            assertTrue(queries.payments(other).records().isEmpty());
            assertTrue(queries.refunds(other).records().isEmpty());
            return true;
        });
    }

    @Test
    void globalProjectionQueriesOmitPayeeAndOptionalMerchantFilterStillNarrows() {
        var order = new Fixture(Kind.ORDER);
        var summary = new Fixture(Kind.SUMMARY, order.aggregate, "merchant");
        apply(order, "order-original", 1L, false);
        apply(summary, "summary-original", 1L, false);

        transactions.readSnapshot(() -> {
            var allOrders = queries.orders(
                    new TradePageFilter(null, null, null, null, null, null, null, 1, 20, null, null, null));
            assertEquals(1L, allOrders.total());
            assertEquals(order.aggregate, allOrders.records().getFirst().orderId());
            var filteredOrders = queries.orders(
                    new TradePageFilter("other-merchant", null, null, null, null, null, null, 1, 20, null, null, null));
            assertTrue(filteredOrders.records().isEmpty());
            assertTrue(queries.refundSummaries(null, Set.of(order.aggregate)).containsKey(order.aggregate));
            assertTrue(queries.refundSummaries("other-merchant", Set.of(order.aggregate))
                    .isEmpty());
            return true;
        });
    }

    @Test
    void merchantRefundNoOccupiedByAnotherRequestIdConflictsWithoutExtraWrites() {
        var first = new Fixture(Kind.REFUND_REQUEST);
        apply(first, "original", 1L, false);

        var rival =
                new Fixture(Kind.REFUND_REQUEST, "aggregate-" + UUID.randomUUID(), "merchant", first.merchantRefundNo);
        var conflict = assertThrows(CommonException.class, () -> apply(rival, "rival", 1L, false));
        assertEquals(SOURCE_CONFLICT.getCode(), conflict.getResultCode().getCode());

        assertCounts(rival, 0, 0);
        assertCounts(first, 1, 1);

        var otherMerchant = new Fixture(
                Kind.REFUND_REQUEST, "aggregate-" + UUID.randomUUID(), "another-merchant", first.merchantRefundNo);
        var ack = apply(otherMerchant, "other-merchant", 1L, false);
        assertEquals("APPLIED", ack.disposition());
        assertCounts(otherMerchant, 1, 1);

        transactions.readSnapshot(() -> {
            var firstView = queries.findRefundRequest("merchant", null, first.merchantRefundNo)
                    .orElseThrow();
            assertEquals(first.aggregate, firstView.refundRequestId());
            var otherView = queries.findRefundRequest("another-merchant", null, first.merchantRefundNo)
                    .orElseThrow();
            assertEquals(otherMerchant.aggregate, otherView.refundRequestId());
            assertTrue(
                    queries.findRefundRequest("merchant", rival.aggregate, null).isEmpty());
            return true;
        });
    }

    private ProjectionAckDTO lifecycle(Fixture fixture, String delivery, long version, PaymentState state) {
        var data = new PaymentSnapshotEventDTO(
                fixture.aggregate,
                "order",
                "merchant",
                1000L,
                "CNY",
                state,
                state == PaymentState.INIT ? null : PaymentBrand.WECHAT,
                state == PaymentState.INIT ? null : AccessMode.DIRECT,
                BusinessTime.external(AT.minusMinutes(1)),
                state == PaymentState.SUCCEEDED ? BusinessTime.external(AT) : null,
                version,
                null);
        return actors.call(
                fixture,
                () -> service.applyPayment(
                        envelope(fixture, delivery, version, "pay.payment.snapshot.realtime.v1", data)));
    }

    private ProjectionAckDTO apply(Fixture fixture, String delivery, long version, boolean changed) {
        return actors.call(fixture, () -> switch (fixture.kind) {
            case ORDER ->
                service.applyOrder(envelope(
                        fixture,
                        delivery,
                        version,
                        "pay.acquire.snapshot.realtime.v1",
                        new OrderSnapshotEventDTO(
                                fixture.aggregate,
                                "merchant",
                                "merchant-order",
                                1000,
                                "CNY",
                                changed ? 200 : 100,
                                0,
                                AcquireOrderState.PENDING,
                                BusinessTime.external(AT.minusMinutes(1)),
                                BusinessTime.external(AT),
                                version,
                                "store-a",
                                "S001",
                                "Shanghai",
                                "M001",
                                "Retail",
                                "profile-a")));
            case PAYMENT ->
                service.applyPayment(envelope(
                        fixture,
                        delivery,
                        version,
                        "pay.payment.snapshot.realtime.v1",
                        new PaymentSnapshotEventDTO(
                                fixture.aggregate,
                                "order",
                                "merchant",
                                1000,
                                "CNY",
                                changed ? PaymentState.UNKNOWN : PaymentState.PROCESSING,
                                PaymentBrand.WECHAT,
                                AccessMode.DIRECT,
                                BusinessTime.external(AT.minusMinutes(1)),
                                null,
                                version,
                                null)));
            case REFUND ->
                service.applyRefund(envelope(
                        fixture,
                        delivery,
                        version,
                        "pay.payment.refund.realtime.v1",
                        new RefundSnapshotEventDTO(
                                fixture.aggregate,
                                "refund-request",
                                "payment",
                                "order",
                                "merchant",
                                1000,
                                "CNY",
                                changed ? RefundState.UNKNOWN : RefundState.PROCESSING,
                                BusinessTime.external(AT.minusMinutes(1)),
                                null,
                                version)));
            case SUMMARY ->
                service.applyRefundSummary(envelope(
                        fixture,
                        delivery,
                        version,
                        "pay.payment.refund-summary.realtime.v1",
                        new OrderRefundSummaryEventDTO(
                                fixture.aggregate, "merchant", "CNY", 0, changed ? 200 : 100, version)));
            case REFUND_REQUEST ->
                service.applyRefundRequest(envelope(
                        fixture,
                        delivery,
                        version,
                        RefundRequestSnapshotDTO.TYPE,
                        new RefundRequestSnapshotDTO(
                                fixture.aggregate,
                                "order",
                                fixture.payee,
                                fixture.merchantRefundNo,
                                1000,
                                "CNY",
                                "PROCESSING",
                                changed ? 200 : 100,
                                0,
                                0,
                                BusinessTime.external(AT.minusMinutes(1)),
                                version)));
        });
    }

    private <T> EventEnvelope<T> envelope(Fixture fixture, String delivery, long version, String type, T data) {
        return new EventEnvelope<>(
                delivery,
                "event-" + fixture.aggregate + "-" + version,
                fixture.kind.producer,
                type,
                1,
                fixture.aggregate,
                version,
                BusinessTime.external(AT),
                data);
    }

    private Map<String, Object> row(Fixture fixture) {
        return transactions.readSnapshot(() -> jdbc.queryForMap(
                "SELECT * FROM " + fixture.kind.table + " WHERE " + fixture.kind.key + " = ?", fixture.aggregate));
    }

    private void assertCounts(Fixture fixture, long projections, long accepted) {
        transactions.readSnapshot(() -> {
            assertEquals(
                    projections,
                    jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM "
                                            + fixture.kind.table
                                            + " WHERE "
                                            + fixture.kind.key
                                            + " = ?",
                                    Long.class,
                                    fixture.aggregate)
                            .longValue());
            assertEquals(
                    accepted,
                    jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM realtime_trade_projection_receipt WHERE aggregate_id = ?",
                                    Long.class,
                                    fixture.aggregate)
                            .longValue());
            return true;
        });
    }

    private void assertVersion(Fixture fixture, long version, FixtureSession db) {
        transactions.readSnapshot(() -> {
            db.assertNow()
                    .expect(
                            RowKey.of(fixture.kind.table, fixture.kind.key, fixture.aggregate),
                            "source_version",
                            version);
            return true;
        });
    }

    private List<Outcome> race(Supplier<ProjectionAckDTO> first, Supplier<ProjectionAckDTO> second) throws Exception {
        var ready = new CyclicBarrier(2);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> outcome(ready, first));
            var b = workers.submit(() -> outcome(ready, second));
            return List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
        }
    }

    private Outcome outcome(CyclicBarrier ready, Supplier<ProjectionAckDTO> work) throws Exception {
        ready.await(10, TimeUnit.SECONDS);
        try {
            return new Outcome(work.get(), null);
        } catch (CommonException failure) {
            return new Outcome(null, failure.getResultCode().getCode());
        }
    }

    enum Kind {
        ORDER("acquire", "order", "realtime_trade_order_projection", "order_id"),
        PAYMENT("payment", "payment", "realtime_trade_payment_projection", "payment_id"),
        REFUND("acquire", "refund", "realtime_trade_refund_projection", "refund_id"),
        SUMMARY("acquire", "refund-summary", "realtime_trade_refund_summary", "order_id"),
        REFUND_REQUEST("acquire", "refund-request", "realtime_trade_refund_request_projection", "refund_request_id");
        final String producer;
        final String permission;
        final String table;
        final String key;

        Kind(String producer, String permission, String table, String key) {
            this.producer = producer;
            this.permission = permission;
            this.table = table;
            this.key = key;
        }
    }

    private static class Fixture {
        final Kind kind;
        final String aggregate;
        final String payee;
        final String merchantRefundNo;

        Fixture(Kind kind) {
            this(kind, "aggregate-" + UUID.randomUUID(), "merchant");
        }

        Fixture(Kind kind, String aggregate, String payee) {
            this(kind, aggregate, payee, "mr-" + aggregate);
        }

        Fixture(Kind kind, String aggregate, String payee, String merchantRefundNo) {
            this.kind = kind;
            this.aggregate = aggregate;
            this.payee = payee;
            this.merchantRefundNo = merchantRefundNo;
        }
    }

    private record Outcome(ProjectionAckDTO ack, String failure) {}

    /** Only the trusted actor adapter is supplied by the test; each racing caller owns its scope. */
    static class Actors implements RealtimeActorProvider {
        private final ThreadLocal<RealtimeActor> current = new ThreadLocal<>();

        @Override
        public RealtimeActor current() {
            return current.get();
        }

        <T> T call(Fixture fixture, Supplier<T> work) {
            current.set(new RealtimeActor(
                    fixture.kind.producer, null, Set.of("pay:realtime:projection:" + fixture.kind.permission)));
            try {
                return work.get();
            } finally {
                current.remove();
            }
        }
    }

    /** Injects failure only after the actual JDBC insert of the receipt. */
    static class FaultingReceipts extends ProjectionReceiptGatewayImpl {
        final AtomicBoolean failAfterInsert = new AtomicBoolean();

        FaultingReceipts(NamedParameterJdbcTemplate jdbc, TradeStorageConverter converter, Clock clock) {

            super(jdbc, converter, clock);
        }

        @Override
        public void insert(ProjectionReceipt receipt) {
            super.insert(receipt);
            if (failAfterInsert.compareAndSet(true, false)) {
                throw new IllegalStateException("Injected after actual receipt insert");
            }
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = PersistenceExceptionTranslationAutoConfiguration.class)
    @ComponentScan(basePackageClasses = {TradeStorageConverter.class, TradeProjectionConverter.class})
    @Import({
        TradeProjectionGatewayImpl.class,
        TradeProjectionCodecImpl.class,
        RealtimeTransactions.class,
        TradeProjectionService.class
    })
    static class Application {
        @Bean
        Actors actors() {
            return new Actors();
        }

        @Bean
        FaultingReceipts receipts(NamedParameterJdbcTemplate jdbc, TradeStorageConverter converter, Clock clock) {

            return new FaultingReceipts(jdbc, converter, clock);
        }

        @Bean("realtimeClock")
        Clock realtimeClock() {
            return Clock.fixed(AT.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        }
    }
}
