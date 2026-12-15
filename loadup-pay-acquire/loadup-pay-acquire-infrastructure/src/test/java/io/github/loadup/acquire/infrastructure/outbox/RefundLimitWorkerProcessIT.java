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
package io.github.loadup.acquire.infrastructure.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariDataSource;
import io.github.loadup.acquire.app.service.OrderCreationTransactions;
import io.github.loadup.acquire.app.service.RefundBusinessEvents;
import io.github.loadup.acquire.infrastructure.repository.DatabaseResetExtension;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.components.testcontainers.annotation.ContainerType;
import io.github.loadup.components.testcontainers.annotation.EnableTestContainers;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundFinancialEvidence;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.contracts.payment.limit.LimitRestoreDTO;
import io.github.loadup.contracts.payment.limit.LimitRestoreResult;
import io.github.loadup.limitcenter.client.command.LimitRefundRestoreCommand;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.testify.starter.TestifyTest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.PersistenceExceptionTranslationAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

@TestifyTest(
        classes = RefundLimitWorkerProcessIT.Application.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"loadup.task.worker-enabled=false", "loadup.task.max-attempts=5"})
@EnableTestContainers(value = ContainerType.POSTGRESQL, reuse = false)
@ExtendWith(DatabaseResetExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RefundLimitWorkerProcessIT {
    private static final String REFUND_ID = "refund-a02f08";
    private static final String REFUND_REQUEST_ID = "refund-request-a02f08";
    private static final String REFUND_EVIDENCE_ID = "refund-evidence-a02f08";
    private static final String PAYMENT_ID = "payment-a02f08";
    private static final String ORDER_ID = "order-a02f08";
    private static final String ALLOCATION_ID = "allocation-a02f08";
    private static final String OPERATION_ID = "operation-a02f08";
    private static final String MERCHANT_ID = "merchant-a02f08";
    private static final String TERMINAL_EVIDENCE_ID = "payment-evidence-a02f08";
    private static final String ACTIVE_ATTEMPT_ID = "payment-attempt-a02f08";
    private static final OffsetDateTime INITIATED_AT = OffsetDateTime.parse("2026-10-26T12:00:00+08:00");
    private static final OffsetDateTime SUCCEEDED_AT = OffsetDateTime.parse("2026-10-26T12:00:10+08:00");
    private static final JsonMapper JSON =
            JsonUtil.customize(JsonMapper.builder()).build();

    private static final PaymentFinancialEvidence PAYMENT = new PaymentFinancialEvidence(
            1,
            PAYMENT_ID,
            ORDER_ID,
            ALLOCATION_ID,
            OPERATION_ID,
            MERCHANT_ID,
            10_000L,
            "CNY",
            PaymentState.SUCCEEDED,
            3L,
            TERMINAL_EVIDENCE_ID,
            ACTIVE_ATTEMPT_ID,
            INITIATED_AT,
            SUCCEEDED_AT,
            false);
    private static final RefundFinancialEvidence EVIDENCE = new RefundFinancialEvidence(
            1, REFUND_ID, REFUND_REQUEST_ID, 2L, REFUND_EVIDENCE_ID, 2_500L, 4_000L, 4L, SUCCEEDED_AT, PAYMENT);
    private static final LimitRefundRestoreCommand COMMAND = new LimitRefundRestoreCommand(
            PAYMENT.operationId(),
            PAYMENT.paymentId(),
            EVIDENCE.refundId(),
            EVIDENCE.refundVersion(),
            EVIDENCE.refundEvidenceId(),
            EVIDENCE.amountMinor(),
            EVIDENCE.cumulativePaymentRefundedMinor(),
            PAYMENT.currency(),
            EVIDENCE.refundEvidenceId(),
            EVIDENCE);
    private static final LimitRestoreDTO ACK = new LimitRestoreDTO(
            COMMAND.operationId(),
            COMMAND.paymentId(),
            COMMAND.refundId(),
            COMMAND.refundVersion(),
            COMMAND.businessEventId(),
            COMMAND.refundEvidenceId(),
            COMMAND.cumulativePaymentRefundedMinor(),
            COMMAND.cumulativePaymentRefundedMinor(),
            EVIDENCE.paymentRefundVersion(),
            LimitRestoreResult.RESTORED,
            COMMAND.cumulativePaymentRefundedMinor(),
            false);

    private final RefundBusinessEvents events;
    private final OrderCreationTransactions transactions;
    private final JdbcTemplate jdbc;
    private final String jdbcUrl;
    private final String dbUser;
    private final String dbPassword;
    private final Map<Process, Path> activeProcesses = new ConcurrentHashMap<>();
    private RefundLimitWorkerStub stub;

    @Autowired
    RefundLimitWorkerProcessIT(
            RefundBusinessEvents events,
            OrderCreationTransactions transactions,
            DataSource dataSource,
            JdbcTemplate jdbc) {
        this.events = events;
        this.transactions = transactions;
        this.jdbc = jdbc;
        if (dataSource instanceof HikariDataSource hikari) {
            this.jdbcUrl = hikari.getJdbcUrl();
            this.dbUser = hikari.getUsername();
            this.dbPassword = hikari.getPassword();
        } else {
            try (var connection = dataSource.getConnection()) {
                this.jdbcUrl = connection.getMetaData().getURL();
                this.dbUser = connection.getMetaData().getUserName();
                this.dbPassword = "";
            } catch (Exception failure) {
                throw new IllegalStateException("Unable to inspect test datasource", failure);
            }
        }
    }

    @BeforeEach
    void openStub() throws IOException {
        stub = new RefundLimitWorkerStub();
    }

    @AfterEach
    void cleanup() {
        try {
            for (Process process : new ArrayList<>(activeProcesses.keySet())) {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    try {
                        if (!process.waitFor(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("Worker process did not terminate after forced destroy");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            if (stub != null) {
                stub.close();
                stub.assertHealthy();
            }
        } finally {
            for (Path log : activeProcesses.values()) {
                try {
                    Files.deleteIfExists(log);
                } catch (IOException ignored) {
                    // Best-effort cleanup of worker logs.
                }
            }
            activeProcesses.clear();
        }
    }

    @Test
    void wrongScopeTokenIsRejectedWithoutSideEffectsAndRetriedByBackgroundWorker() throws Exception {
        stub.issueScope("pay:limit:refund:read");
        awaitCommittedLimitTask();
        startWorker(stub, 2_000, 500, 100);

        AtomicReference<TaskRow> retried = new AtomicReference<>();
        await("background worker retries rejected restore", Duration.ofSeconds(25), () -> {
            TaskRow row = findTask().orElse(null);
            List<RefundLimitWorkerStub.ResourceAttempt> attempts = stub.attempts();
            if (row == null
                    || row.attempts() < 2
                    || !"PENDING".equals(row.status())
                    || attempts.size() < 2
                    || attempts.stream().anyMatch(attempt -> attempt.status() != 403)) {
                return false;
            }
            retried.set(row);
            return true;
        });

        TaskRow row = retried.get();
        assertEquals(RefundBusinessEvents.LIMIT_TASK, row.taskType());
        assertEquals(REFUND_ID, row.bizId());
        assertEquals(JsonUtil.toJson(EVIDENCE), row.payload());
        assertTrue(row.attempts() >= 2);
        assertEquals(1L, taskCount());
        assertEquals(0, stub.appliedCount());
        assertTrue(stub.storedAcks().isEmpty());
        assertTrue(stub.responses().isEmpty());
        assertTrue(stub.tokenRequestCount() >= 1);
        assertTrue(stub.issuedScopes().stream().allMatch("pay:limit:refund:read"::equals));
        List<RefundLimitWorkerStub.ResourceAttempt> attempts = stub.attempts();
        assertTrue(attempts.size() >= 2);
        for (RefundLimitWorkerStub.ResourceAttempt attempt : attempts) {
            assertEquals("POST", attempt.method());
            assertEquals(LimitCenterHttpService.RESTORE_REFUND_PATH, attempt.path());
            assertEquals(403, attempt.status());
            assertNotNull(attempt.tokenDigest());
        }
    }

    @Test
    void killedWorkerLeaseExpiresAndSecondProcessReclaimsSameTaskApplyingOnce() throws Exception {
        stub.blockFirstAck();
        stub.blockSecondAck();
        awaitCommittedLimitTask();

        Process firstWorker = startWorker(stub, 6_000, 300, 100);
        await("first worker claim running with blocked ACK", Duration.ofSeconds(25), () -> {
            TaskRow row = findTask().orElse(null);
            return row != null
                    && "RUNNING".equals(row.status())
                    && row.attempts() == 1
                    && row.claimToken() != null
                    && stub.isFirstAckBlocked()
                    && stub.validAttempts().size() == 1;
        });
        TaskRow firstClaim = findTask().orElseThrow();
        assertEquals(RefundBusinessEvents.LIMIT_TASK, firstClaim.taskType());
        assertEquals(REFUND_ID, firstClaim.bizId());
        assertEquals(JsonUtil.toJson(EVIDENCE), firstClaim.payload());
        assertEquals(1, firstClaim.attempts());
        assertNotNull(firstClaim.claimToken());
        assertEquals(1, stub.appliedCount());
        assertTrue(stub.responses().isEmpty());

        firstWorker.destroyForcibly();
        assertTrue(firstWorker.waitFor(10, TimeUnit.SECONDS));
        assertFalse(firstWorker.isAlive());
        Path firstWorkerLog = activeProcesses.remove(firstWorker);
        if (firstWorkerLog != null) {
            Files.deleteIfExists(firstWorkerLog);
        }

        TaskRow afterDeath = findTask().orElseThrow();
        assertEquals("RUNNING", afterDeath.status());
        assertEquals(1, afterDeath.attempts());
        assertEquals(firstClaim.id(), afterDeath.id());
        assertEquals(firstClaim.claimToken(), afterDeath.claimToken());
        assertEquals(firstClaim.payload(), afterDeath.payload());
        assertTrue(afterDeath.dbNow().isBefore(firstClaim.leaseUntil()));
        stub.releaseFirstAck();

        startWorker(stub, 6_000, 300, 100);
        await("second worker reclaims after natural lease expiry", Duration.ofSeconds(25), () -> {
            TaskRow row = findTask().orElse(null);
            return row != null
                    && "RUNNING".equals(row.status())
                    && row.attempts() == 2
                    && row.claimToken() != null
                    && !row.claimToken().equals(firstClaim.claimToken())
                    && stub.isSecondAckBlocked()
                    && stub.validAttempts().size() == 2;
        });
        TaskRow secondClaim = findTask().orElseThrow();
        assertEquals(firstClaim.id(), secondClaim.id());
        assertEquals(firstClaim.bizId(), secondClaim.bizId());
        assertEquals(firstClaim.payload(), secondClaim.payload());
        assertEquals(2, secondClaim.attempts());
        assertFalse(
                secondClaim.updatedAt().isBefore(firstClaim.leaseUntil()),
                "reclaim must happen at or after the expired lease");
        assertFalse(secondClaim.claimToken().equals(firstClaim.claimToken()), "reclaim must use a new claim token");

        stub.releaseSecondAck();
        await("completed task deleted after second ACK", Duration.ofSeconds(20), () -> taskCount() == 0L);

        List<RefundLimitWorkerStub.ResourceAttempt> requests = stub.validAttempts();
        assertEquals(2, requests.size());
        for (RefundLimitWorkerStub.ResourceAttempt request : requests) {
            assertEquals("POST", request.method());
            assertEquals(LimitCenterHttpService.RESTORE_REFUND_PATH, request.path());
            assertNotNull(request.tokenDigest());
            assertEquals(COMMAND, request.command());
            assertEquals(2_500L, request.command().refundAmountMinor());
            assertEquals(4_000L, request.command().cumulativePaymentRefundedMinor());
            assertEquals(
                    10_000L, request.command().financialEvidence().payment().amountMinor());
            assertEquals(EVIDENCE, request.command().financialEvidence());
        }
        assertEquals(requests.get(0).rawBody(), requests.get(1).rawBody());
        String firstTokenDigest = requests.get(0).tokenDigest();
        String secondTokenDigest = requests.get(1).tokenDigest();
        assertNotNull(firstTokenDigest);
        assertNotNull(secondTokenDigest);
        assertFalse(
                Objects.equals(firstTokenDigest, secondTokenDigest),
                "second process must obtain a different service token");
        assertEquals(1, stub.appliedCount());
        assertEquals(List.of(ACK), stub.storedAcks());
        List<String> responses = stub.responses();
        assertEquals(2, responses.size());
        for (String response : responses) {
            assertResponseJson(response, SuccessResponse.of(ACK));
        }
        assertTrue(findTask().isEmpty());
        assertEquals(0L, taskCount());
    }

    private void awaitCommittedLimitTask() {
        transactions.writeLocal(() -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            events.restoreLimit(EVIDENCE);
            return true;
        });
        TaskRow task = findTask().orElseThrow();
        assertEquals(RefundBusinessEvents.LIMIT_TASK, task.taskType());
        assertEquals(REFUND_ID, task.bizId());
        assertEquals(JsonUtil.toJson(EVIDENCE), task.payload());
        assertEquals("PENDING", task.status());
        assertEquals(0, task.attempts());
        assertEquals(1L, taskCount());
    }

    private Process startWorker(RefundLimitWorkerStub workerStub, long leaseMs, long retryMs, long pollMs)
            throws IOException {
        String javaExecutable =
                Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path");
        if (classpath == null || classpath.isBlank()) {
            classpath = System.getProperty("java.class.path");
        }
        Path log = Files.createTempFile("f07-worker-", ".log");
        ProcessBuilder builder =
                new ProcessBuilder(javaExecutable, "-cp", classpath, RefundLimitWorkerProcessMain.class.getName());
        builder.redirectErrorStream(true);
        builder.redirectOutput(log.toFile());
        Map<String, String> environment = builder.environment();
        environment.put("F07_DB_URL", jdbcUrl);
        environment.put("F07_DB_USER", dbUser);
        environment.put("F07_DB_PASSWORD", dbPassword == null ? "" : dbPassword);
        environment.put("F07_TOKEN_URI", workerStub.tokenUri());
        environment.put("F07_LIMIT_BASE_URI", workerStub.baseUrl());
        environment.put("F07_CLIENT_SECRET", workerStub.clientSecret());
        environment.put("F07_LEASE_MS", Long.toString(leaseMs));
        environment.put("F07_RETRY_MS", Long.toString(retryMs));
        environment.put("F07_POLL_MS", Long.toString(pollMs));
        Process process = builder.start();
        activeProcesses.put(process, log);
        return process;
    }

    private void await(String description, Duration timeout, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            stub.assertHealthy();
            for (Map.Entry<Process, Path> entry : activeProcesses.entrySet()) {
                Process process = entry.getKey();
                if (!process.isAlive()) {
                    throw new AssertionError("Worker process exited unexpectedly with code " + process.exitValue()
                            + ", log: " + entry.getValue());
                }
            }
            if (condition.getAsBoolean()) {
                return;
            }
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("Timed out waiting for " + description);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for " + description, interrupted);
            }
        }
    }

    private Optional<TaskRow> findTask() {
        List<TaskRow> rows = jdbc.query(
                """
                SELECT id, task_type, biz_id, payload, status, attempts, claim_token,
                       lease_until, updated_at, clock_timestamp()::timestamp AS db_now
                FROM loadup_task
                WHERE task_type = ? AND biz_id = ?
                """,
                (rs, rowNum) -> new TaskRow(
                        rs.getString("id"),
                        rs.getString("task_type"),
                        rs.getString("biz_id"),
                        rs.getString("payload"),
                        rs.getString("status"),
                        rs.getInt("attempts"),
                        rs.getString("claim_token"),
                        rs.getObject("lease_until", LocalDateTime.class),
                        rs.getObject("updated_at", LocalDateTime.class),
                        rs.getObject("db_now", LocalDateTime.class)),
                RefundBusinessEvents.LIMIT_TASK,
                REFUND_ID);
        return rows.stream().findFirst();
    }

    private long taskCount() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM loadup_task", Long.class);
        return count == null ? 0L : count;
    }

    private static void assertResponseJson(String raw, SuccessResponse<?> expected) {
        try {
            assertEquals(JSON.readTree(JSON.writeValueAsBytes(expected)), JSON.readTree(raw));
        } catch (Exception failure) {
            throw new AssertionError("Unable to compare response JSON", failure);
        }
    }

    record TaskRow(
            String id,
            String taskType,
            String bizId,
            String payload,
            String status,
            int attempts,
            String claimToken,
            LocalDateTime leaseUntil,
            LocalDateTime updatedAt,
            LocalDateTime dbNow) {}

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = PersistenceExceptionTranslationAutoConfiguration.class)
    @Import({OrderCreationTransactions.class})
    static class Application {
        @Bean
        RefundBusinessEvents refundBusinessEvents(TaskTemplate tasks, IdGenerator ids) {
            return new RefundBusinessEvents(tasks, ids, Clock.systemUTC());
        }

        @Bean(destroyMethod = "close")
        SimpleMeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }
}
