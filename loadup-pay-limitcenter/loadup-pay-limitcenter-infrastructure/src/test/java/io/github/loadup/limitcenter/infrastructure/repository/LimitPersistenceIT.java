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

import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.EXCEEDED;
import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.EXECUTION_FENCED;
import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.OUTCOME_UNKNOWN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.commercial.limit.LimitMetric;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivateCommand;
import io.github.loadup.contracts.commercial.limit.LimitPolicyHash;
import io.github.loadup.contracts.commercial.limit.LimitRuleDTO;
import io.github.loadup.contracts.commercial.limit.LimitWindowType;
import io.github.loadup.contracts.commercial.terms.RefundAmountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundCountRestorePolicy;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.contracts.payment.limit.LimitReleaseDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationState;
import io.github.loadup.limitcenter.app.converter.LimitConverter;
import io.github.loadup.limitcenter.app.converter.LimitSettlementConverter;
import io.github.loadup.limitcenter.app.port.ExecutionPermitIssuer;
import io.github.loadup.limitcenter.app.port.PaymentEvidenceClient;
import io.github.loadup.limitcenter.app.security.LimitActor;
import io.github.loadup.limitcenter.app.security.LimitActorProvider;
import io.github.loadup.limitcenter.app.service.LimitExecutionService;
import io.github.loadup.limitcenter.app.service.LimitPolicyService;
import io.github.loadup.limitcenter.app.service.LimitReservationService;
import io.github.loadup.limitcenter.app.service.LimitSettlementService;
import io.github.loadup.limitcenter.app.service.LimitTransactions;
import io.github.loadup.limitcenter.client.command.LimitBeginExecutionCommand;
import io.github.loadup.limitcenter.client.command.LimitConfirmCommand;
import io.github.loadup.limitcenter.client.command.LimitExecutionVerifyCommand;
import io.github.loadup.limitcenter.client.command.LimitReleaseCommand;
import io.github.loadup.limitcenter.client.command.LimitReserveCommand;
import io.github.loadup.limitcenter.domain.gateway.LimitPolicyGateway;
import io.github.loadup.limitcenter.domain.gateway.MerchantLimitGateway;
import io.github.loadup.limitcenter.infrastructure.codec.LimitPolicyCodec;
import io.github.loadup.limitcenter.infrastructure.config.LimitPermitProperties;
import io.github.loadup.limitcenter.infrastructure.converter.LimitSettlementStorageConverter;
import io.github.loadup.limitcenter.infrastructure.converter.LimitStorageConverter;
import io.github.loadup.limitcenter.infrastructure.security.HmacExecutionPermitIssuer;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

class LimitPersistenceIT {
    private static final String POLICY = "policy";
    private static final String MERCHANT = "merchant";
    private static final LocalDateTime INITIATED_AT = LocalDateTime.of(2026, 10, 23, 10, 0);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 23, 12, 0);
    private static final Clock CLOCK =
            Clock.fixed(NOW.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone());
    private static final String KEY_1 = "key1";
    private static final String KEY_2 = "key2";
    private static final String SECRET_1 = "s1".repeat(16);
    private static final String SECRET_2 = "s2".repeat(16);

    @Test
    void activatesPolicyAndSerializesConcurrentReservationsAgainstOneQuota() throws Exception {
        try (var database = new PostgreSQLContainer("postgres:19-alpine");
                var context = converterContext();
                var validation = Validation.buildDefaultValidatorFactory()) {
            database.start();
            var fixture = prepare(database, context, validation);
            var activation = fixture.policyService.activate(policyCommand(1, 10_000, 2));
            assertEquals(1, activation.policyVersion());
            assertEquals(activation, fixture.policyService.activate(policyCommand(1, 10_000, 2)));

            var start = new CountDownLatch(1);
            try (var workers = Executors.newFixedThreadPool(2)) {
                List<Future<Object>> results = new ArrayList<>();
                for (String operation : List.of("operation-a", "operation-b")) {
                    results.add(workers.submit(() -> {
                        start.await(5, TimeUnit.SECONDS);
                        try {
                            return fixture.reservationService.reserve(reserveCommand(
                                    operation,
                                    "payment-" + operation,
                                    "order-" + operation,
                                    6_000,
                                    activation.policyHash()));
                        } catch (CommonException failure) {
                            return failure;
                        }
                    }));
                }
                start.countDown();
                int accepted = 0;
                int rejected = 0;
                LimitReservationDTO winner = null;
                for (var result : results) {
                    Object value = result.get(15, TimeUnit.SECONDS);
                    if (value instanceof LimitReservationDTO reservation) {
                        accepted++;
                        winner = reservation;
                    } else {
                        assertSame(EXCEEDED, ((CommonException) value).getResultCode());
                        rejected++;
                    }
                }
                assertEquals(1, accepted);
                assertEquals(1, rejected);
                assertEquals(LimitReservationState.RESERVED, winner.state());
                assertEquals(
                        winner,
                        fixture.reservationService.reserve(reserveCommand(
                                winner.operationId(),
                                "payment-" + winner.operationId(),
                                "order-" + winner.operationId(),
                                6_000,
                                activation.policyHash())));
            }
            assertEquals(1, count(fixture.jdbc, "limit_reservation"));
            assertEquals(1, count(fixture.jdbc, "limit_operation_gate"));
            assertEquals(6_000, bucketValue(fixture.jdbc, "amount", "held_value"));
            assertEquals(0, bucketValue(fixture.jdbc, "amount", "used_value"));
            assertEquals(1, bucketValue(fixture.jdbc, "count", "held_value"));
        }
    }

    @Test
    void rollsBackReservationAcrossBucketsWhenItemInsertFails() {
        try (var database = new PostgreSQLContainer("postgres:19-alpine");
                var context = converterContext();
                var validation = Validation.buildDefaultValidatorFactory()) {
            database.start();
            var fixture = prepare(database, context, validation);
            var activation = fixture.policyService.activate(policyCommand(1, 50_000, 10));
            var first = fixture.reservationService.reserve(
                    reserveCommand("operation-1", "payment-1", "order-1", 6_000, activation.policyHash()));
            assertEquals(LimitReservationState.RESERVED, first.state());

            fixture.jdbc.execute("""
                    CREATE FUNCTION fail_large_item() RETURNS trigger AS $$
                    BEGIN
                        IF NEW.reserved_value = 7777 THEN
                            RAISE EXCEPTION 'injected item failure';
                        END IF;
                        RETURN NEW;
                    END;
                    $$ LANGUAGE plpgsql
                    """);
            fixture.jdbc.execute("""
                    CREATE TRIGGER fail_large_item_trigger BEFORE INSERT ON limit_reservation_item
                    FOR EACH ROW EXECUTE FUNCTION fail_large_item()
                    """);
            assertThrows(
                    RuntimeException.class,
                    () -> fixture.reservationService.reserve(
                            reserveCommand("operation-2", "payment-2", "order-2", 7_777, activation.policyHash())));
            fixture.jdbc.execute("DROP TRIGGER fail_large_item_trigger ON limit_reservation_item");
            fixture.jdbc.execute("DROP FUNCTION fail_large_item()");

            assertEquals(1, count(fixture.jdbc, "limit_reservation"));
            assertEquals(1, count(fixture.jdbc, "limit_operation_gate"));
            assertEquals(2, count(fixture.jdbc, "limit_reservation_item"));
            assertEquals(6_000, bucketValue(fixture.jdbc, "amount", "held_value"));
            assertEquals(1, bucketValue(fixture.jdbc, "count", "held_value"));

            var second = fixture.reservationService.reserve(
                    reserveCommand("operation-2", "payment-2", "order-2", 7_777, activation.policyHash()));
            assertEquals(LimitReservationState.RESERVED, second.state());
            assertEquals(2, count(fixture.jdbc, "limit_reservation"));
            assertEquals(13_777, bucketValue(fixture.jdbc, "amount", "held_value"));
            assertEquals(2, bucketValue(fixture.jdbc, "count", "held_value"));
        }
    }

    @Test
    void issuesRotatablePermitsAndKeepsReleaseBeforeReserveFenced() {
        try (var database = new PostgreSQLContainer("postgres:19-alpine");
                var context = converterContext();
                var validation = Validation.buildDefaultValidatorFactory()) {
            database.start();
            var fixture = prepare(database, context, validation);
            var activation = fixture.policyService.activate(policyCommand(1, 50_000, 10));
            var reserved = fixture.reservationService.reserve(
                    reserveCommand("operation-1", "payment-1", "order-1", 6_000, activation.policyHash()));
            var attempt = new LimitBeginExecutionCommand("operation-1", "attempt-1", "request-1", null);
            var issued = fixture.executionService.beginExecution(attempt);
            assertEquals(issued, fixture.executionService.beginExecution(attempt));
            assertSame(
                    IDEMPOTENCY_CONFLICT,
                    assertThrows(
                                    CommonException.class,
                                    () -> fixture.executionService.beginExecution(new LimitBeginExecutionCommand(
                                            "operation-1", "attempt-1", "request-other", null)))
                            .getResultCode());

            var rotated = fixture.executionWith(new HmacExecutionPermitIssuer(
                    new LimitPermitProperties(KEY_2, Map.of(KEY_1, SECRET_1, KEY_2, SECRET_2))));
            var replayed = rotated.beginExecution(attempt);
            assertEquals(issued, replayed);
            assertTrue(rotated.verifyExecution(verifyCommand(reserved, 6_000, "attempt-1", issued.permit()))
                    .valid());
            var mismatched = rotated.verifyExecution(verifyCommand(reserved, 6_000, "attempt-1", "0".repeat(64)));
            assertFalse(mismatched.valid());
            assertEquals("PERMIT_MISMATCH", mismatched.reasonCode());
            assertSame(
                    OUTCOME_UNKNOWN,
                    assertThrows(
                                    CommonException.class,
                                    () -> rotated.beginExecution(new LimitBeginExecutionCommand(
                                            "operation-1", "attempt-2", "request-2", null)))
                            .getResultCode());

            var success = evidence(
                    "payment-1", "order-1", "operation-1", 6_000, PaymentState.SUCCEEDED, "attempt-1", "proof-ok");
            var confirm = new LimitConfirmCommand(
                    "operation-1",
                    "payment-1",
                    3,
                    "event-confirm",
                    "proof-ok",
                    6_000,
                    "CNY",
                    BusinessTime.external(INITIATED_AT.plusSeconds(30)),
                    success);
            assertEquals(
                    LimitReservationState.CONFIRMED,
                    fixture.settlementService.confirm(confirm).state());
            assertEquals(fixture.settlementService.confirm(confirm), fixture.settlementService.confirm(confirm));
            assertEquals(1, count(fixture.jdbc, "limit_settlement_receipt"));
            assertEquals(6_000, bucketValue(fixture.jdbc, "amount", "used_value"));
            assertEquals(0, bucketValue(fixture.jdbc, "amount", "held_value"));
            assertEquals(1, bucketValue(fixture.jdbc, "count", "used_value"));
            assertEquals(0, bucketValue(fixture.jdbc, "count", "held_value"));

            var reservedNext = fixture.reservationService.reserve(
                    reserveCommand("operation-2", "payment-2", "order-2", 4_000, activation.policyHash()));
            fixture.executionService.beginExecution(
                    new LimitBeginExecutionCommand("operation-2", "attempt-2", "request-2", null));
            assertEquals(6_000, bucketValue(fixture.jdbc, "amount", "used_value"));
            assertEquals(4_000, bucketValue(fixture.jdbc, "amount", "held_value"));
            var release = new LimitReleaseCommand(
                    "operation-2",
                    "payment-2",
                    3,
                    "event-release",
                    "proof-closed",
                    "CLOSED",
                    evidence("payment-2", "order-2", "operation-2", 4_000, PaymentState.CLOSED, null, "proof-closed"));
            LimitReleaseDTO released = fixture.settlementService.release(release);
            assertTrue(released.fenced());
            assertEquals(LimitReservationState.RELEASED, released.reservation().state());
            assertEquals(0, bucketValue(fixture.jdbc, "amount", "held_value"));
            assertEquals(0, bucketValue(fixture.jdbc, "count", "held_value"));
            assertEquals("FENCED", gateState(fixture.jdbc, "operation-2"));
            assertSame(
                    EXECUTION_FENCED,
                    assertThrows(
                                    CommonException.class,
                                    () -> fixture.reservationService.reserve(reserveCommand(
                                            "operation-2", "payment-2", "order-2", 4_000, activation.policyHash())))
                            .getResultCode());
            var lateRelease = new LimitReleaseCommand(
                    "operation-3",
                    "payment-3",
                    3,
                    "event-release-late",
                    "proof-closed-late",
                    "CLOSED",
                    evidence(
                            "payment-3",
                            "order-3",
                            "operation-3",
                            4_000,
                            PaymentState.CLOSED,
                            null,
                            "proof-closed-late"));
            assertTrue(fixture.settlementService.release(lateRelease).fenced());
            assertTrue(fixture.settlementService.release(lateRelease).fenced());
            assertEquals("FENCED", gateState(fixture.jdbc, "operation-3"));
            assertSame(
                    EXECUTION_FENCED,
                    assertThrows(
                                    CommonException.class,
                                    () -> fixture.reservationService.reserve(reserveCommand(
                                            "operation-3", "payment-3", "order-3", 4_000, activation.policyHash())))
                            .getResultCode());
            assertEquals(
                    0,
                    fixture.jdbc.queryForObject(
                            "SELECT COUNT(*) FROM limit_reservation WHERE operation_id = 'operation-3'",
                            Integer.class));
            assertEquals(3, count(fixture.jdbc, "limit_settlement_receipt"));
        }
    }

    private static AnnotationConfigApplicationContext converterContext() {
        return new AnnotationConfigApplicationContext(
                LimitConverter.class.getPackageName(), LimitStorageConverter.class.getPackageName());
    }

    private static Fixture prepare(
            PostgreSQLContainer database, AnnotationConfigApplicationContext context, ValidatorFactory validation) {
        var dataSource =
                new DriverManagerDataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword());
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration/pay/postgresql/limitcenter")
                .load()
                .migrate();
        var jdbc = new JdbcTemplate(dataSource);
        var named = new NamedParameterJdbcTemplate(dataSource);
        var storage = context.getBean(LimitStorageConverter.class);
        var settlementStorage = context.getBean(LimitSettlementStorageConverter.class);
        var generated = new AtomicInteger();
        var ids = (IdGenerator) () -> "generated-" + generated.incrementAndGet();
        var codec = new LimitPolicyCodec(
                JsonMapper.builder().build(), context.getBean(LimitConverter.class), validation.getValidator());
        var policies = new LimitPolicyGatewayImpl(named, storage, codec, ids, CLOCK);
        var reservations = new MerchantLimitGatewayImpl(storage, named, ids, CLOCK);
        var settlements = new LimitSettlementGatewayImpl(named, settlementStorage, CLOCK);
        var actor = new LimitActor(
                "payment",
                Set.of(
                        "pay:limit:activate",
                        "pay:limit:reserve",
                        "pay:limit:read",
                        "pay:limit:execute",
                        "pay:limit:verify",
                        "pay:limit:expire",
                        "pay:limit:confirm",
                        "pay:limit:release"));
        LimitActorProvider actors = () -> actor;
        var transactions =
                new LimitTransactions(actors, validation.getValidator(), new JdbcTransactionManager(dataSource));
        var converter = context.getBean(LimitConverter.class);
        var permitIssuer = new HmacExecutionPermitIssuer(new LimitPermitProperties(KEY_1, Map.of(KEY_1, SECRET_1)));
        var policyService = new LimitPolicyService(transactions, policies, converter, CLOCK);
        var reservationService =
                new LimitReservationService(transactions, policies, reservations, converter, ids, CLOCK, 120);
        var executionService =
                new LimitExecutionService(transactions, reservations, policies, permitIssuer, converter, CLOCK);
        var settlementService = new LimitSettlementService(
                transactions,
                reservations,
                policies,
                settlements,
                mock(PaymentEvidenceClient.class),
                converter,
                context.getBean(LimitSettlementConverter.class),
                ids,
                validation.getValidator(),
                "payment");
        return new Fixture(
                jdbc,
                transactions,
                policies,
                reservations,
                converter,
                policyService,
                reservationService,
                executionService,
                settlementService);
    }

    private static LimitPolicyActivateCommand policyCommand(int version, long amountThreshold, long countThreshold) {
        var amount = new LimitRuleDTO(
                "rule-amount",
                MERCHANT,
                LimitMetric.AMOUNT,
                "CNY",
                LimitWindowType.DAY,
                DayOfWeek.MONDAY.getValue(),
                amountThreshold,
                true,
                true);
        var count = new LimitRuleDTO(
                "rule-count",
                MERCHANT,
                LimitMetric.PAYMENT_COUNT,
                "CNY",
                LimitWindowType.LIFETIME,
                DayOfWeek.MONDAY.getValue(),
                countThreshold,
                true,
                true);
        var unsigned = new LimitPolicyActivateCommand(
                POLICY,
                version,
                "a".repeat(64),
                MERCHANT,
                RefundAmountRestorePolicy.ORIGINAL_BUCKETS,
                RefundCountRestorePolicy.NO_RESTORE,
                List.of(amount, count));
        return new LimitPolicyActivateCommand(
                POLICY,
                version,
                LimitPolicyHash.compute(unsigned),
                MERCHANT,
                unsigned.refundAmountRestore(),
                unsigned.refundCountRestore(),
                unsigned.rules());
    }

    private static LimitReserveCommand reserveCommand(
            String operation, String payment, String order, long amount, String policyHash) {
        return new LimitReserveCommand(
                operation,
                payment,
                order,
                MERCHANT,
                amount,
                "CNY",
                BusinessTime.external(INITIATED_AT),
                POLICY,
                1,
                policyHash,
                "b".repeat(64));
    }

    private static LimitExecutionVerifyCommand verifyCommand(
            LimitReservationDTO reservation, long amountMinor, String attempt, String permit) {
        return new LimitExecutionVerifyCommand(
                reservation.operationId(), reservation.paymentId(), attempt, 1, amountMinor, "CNY", permit);
    }

    private static PaymentFinancialEvidence evidence(
            String payment,
            String order,
            String operation,
            long amount,
            PaymentState state,
            String attempt,
            String terminalEvidence) {
        return new PaymentFinancialEvidence(
                1,
                payment,
                order,
                "allocation",
                operation,
                MERCHANT,
                amount,
                "CNY",
                state,
                3,
                terminalEvidence,
                attempt,
                BusinessTime.external(INITIATED_AT),
                state == PaymentState.SUCCEEDED ? BusinessTime.external(INITIATED_AT.plusSeconds(30)) : null,
                state != PaymentState.SUCCEEDED);
    }

    private static long bucketValue(JdbcTemplate jdbc, String kind, String column) {
        String tableColumn = switch (column) {
            case "held_value" -> "held_value";
            case "used_value" -> "used_value";
            default -> throw new IllegalArgumentException(column);
        };
        Long value = jdbc.queryForObject(
                "SELECT " + tableColumn + " FROM limit_bucket WHERE deleted = FALSE AND metric = ?",
                Long.class,
                "amount".equalsIgnoreCase(kind) ? "AMOUNT" : "PAYMENT_COUNT");
        return value == null ? 0 : value;
    }

    private static String gateState(JdbcTemplate jdbc, String operation) {
        return jdbc.queryForObject(
                "SELECT state FROM limit_operation_gate WHERE deleted = FALSE AND operation_id = ?",
                String.class,
                operation);
    }

    private static int count(JdbcTemplate jdbc, String table) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE deleted = FALSE", Integer.class);
        return count == null ? 0 : count;
    }

    private record Fixture(
            JdbcTemplate jdbc,
            LimitTransactions transactions,
            LimitPolicyGateway policies,
            MerchantLimitGateway reservations,
            LimitConverter converter,
            LimitPolicyService policyService,
            LimitReservationService reservationService,
            LimitExecutionService executionService,
            LimitSettlementService settlementService) {
        LimitExecutionService executionWith(ExecutionPermitIssuer issuer) {
            return new LimitExecutionService(transactions, reservations, policies, issuer, converter, CLOCK);
        }
    }
}
