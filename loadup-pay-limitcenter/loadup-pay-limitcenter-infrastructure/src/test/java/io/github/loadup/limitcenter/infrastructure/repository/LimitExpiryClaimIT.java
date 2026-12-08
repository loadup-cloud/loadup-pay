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
package io.github.loadup.limitcenter.infrastructure.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.loadup.limitcenter.domain.gateway.MerchantLimitGateway;
import io.github.loadup.limitcenter.domain.gateway.MerchantLimitGateway.ExpiryCandidate;
import io.github.loadup.limitcenter.infrastructure.converter.LimitStorageConverter;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

class LimitExpiryClaimIT {
    private static final int RESERVATION_COUNT = 200;
    private static final int CLAIM_SIZE = 100;
    private static final LocalDateTime EXPIRES_AT = LocalDateTime.of(2026, 10, 26, 11, 59);
    private static final LocalDateTime CUTOFF = LocalDateTime.of(2026, 10, 26, 12, 0);
    private static final LocalDateTime CLAIMED_AT = LocalDateTime.of(2026, 10, 26, 12, 1);
    private static final LocalDateTime LEASE_UNTIL = LocalDateTime.of(2026, 10, 26, 12, 2);

    @ParameterizedTest
    @ValueSource(strings = {"postgresql", "mysql"})
    void concurrentWorkersClaimDisjointBatchesAndLeaseCanBeReclaimedAfterExpiry(String vendor) {
        try (var database = database(vendor);
                var workers = Executors.newSingleThreadExecutor()) {
            database.start();
            var dataSource =
                    new DriverManagerDataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword());
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration/pay/" + vendor + "/limitcenter")
                    .load()
                    .migrate();
            var jdbc = new JdbcTemplate(dataSource);
            var reservations = new MerchantLimitGatewayImpl(
                    Mappers.getMapper(LimitStorageConverter.class),
                    new NamedParameterJdbcTemplate(dataSource),
                    () -> UUID.randomUUID().toString(),
                    Clock.systemUTC());
            var transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
            transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            insertDueReservations(jdbc);

            transaction.executeWithoutResult(status -> {
                Set<String> first =
                        ids(reservations.claimDueReservations(CUTOFF, null, CLAIM_SIZE, CLAIMED_AT, LEASE_UNTIL));
                // Keep the first transaction open until the other replica has committed its claim.
                var other = workers.submit(() -> claim(transaction, reservations, CLAIM_SIZE, CLAIMED_AT, LEASE_UNTIL));
                Set<String> second = ids(Assertions.assertDoesNotThrow(() -> other.get(10, TimeUnit.SECONDS)));
                var union = new HashSet<>(first);
                union.addAll(second);
                assertEquals(CLAIM_SIZE, first.size());
                assertEquals(CLAIM_SIZE, second.size());
                assertEquals(RESERVATION_COUNT, union.size(), "The two claims must cover disjoint rows");
            });

            assertTrue(claim(transaction, reservations, RESERVATION_COUNT, CLAIMED_AT, LEASE_UNTIL)
                    .isEmpty());
            assertEquals(
                    RESERVATION_COUNT,
                    ids(claim(transaction, reservations, RESERVATION_COUNT, LEASE_UNTIL, LEASE_UNTIL.plusMinutes(1)))
                            .size());
        }
    }

    private static JdbcDatabaseContainer<?> database(String vendor) {
        return switch (vendor) {
            case "postgresql" -> new PostgreSQLContainer("postgres:19-alpine");
            case "mysql" -> new MySQLContainer("mysql:8.0");
            default -> throw new IllegalArgumentException(vendor);
        };
    }

    private static List<ExpiryCandidate> claim(
            TransactionTemplate transaction,
            MerchantLimitGateway reservations,
            int limit,
            LocalDateTime now,
            LocalDateTime until) {
        return transaction.execute(status -> reservations.claimDueReservations(CUTOFF, null, limit, now, until));
    }

    private static void insertDueReservations(JdbcTemplate jdbc) {
        String hash = "0".repeat(64);
        for (int index = 0; index < RESERVATION_COUNT; index++) {
            String id = UUID.randomUUID().toString();
            jdbc.update(
                    """
                    INSERT INTO limit_reservation (
                        id, created_at, updated_at, operation_id, payment_id, order_id, payee_merchant_id,
                        amount_minor, currency, policy_id, policy_version, policy_hash, request_digest,
                        caller_service_id, initiated_at, state, reserve_expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 1, 'CNY', ?, 1, ?, ?, 'expiry-it', ?, 'RESERVED', ?)
                    """,
                    id,
                    EXPIRES_AT.minusMinutes(1),
                    EXPIRES_AT.minusMinutes(1),
                    "op-" + id,
                    "pay-" + id,
                    "order-" + id,
                    "merchant-" + id,
                    "policy-" + id,
                    hash,
                    hash,
                    EXPIRES_AT.minusMinutes(1),
                    EXPIRES_AT);
        }
    }

    private static Set<String> ids(List<ExpiryCandidate> candidates) {
        return candidates.stream().map(ExpiryCandidate::id).collect(Collectors.toSet());
    }
}
