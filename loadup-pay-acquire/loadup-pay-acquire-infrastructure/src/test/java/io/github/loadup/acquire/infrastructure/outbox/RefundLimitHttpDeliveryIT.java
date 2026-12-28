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

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.loadup.acquire.app.service.OrderCreationTransactions;
import io.github.loadup.acquire.app.service.RefundBusinessEvents;
import io.github.loadup.acquire.infrastructure.client.AcquireLimitHttpConfiguration;
import io.github.loadup.acquire.infrastructure.repository.DatabaseResetExtension;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpProperties;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.serviceauth.ServiceAccessTokens;
import io.github.loadup.components.task.JdbcTaskRepository;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskHandler;
import io.github.loadup.components.task.TaskStatus;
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
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.PersistenceExceptionTranslationAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

@TestifyTest(
        classes = RefundLimitHttpDeliveryIT.Application.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"loadup.task.worker-enabled=false", "loadup.task.max-attempts=5"})
@EnableTestContainers(value = ContainerType.POSTGRESQL, reuse = false)
@ExtendWith(DatabaseResetExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RefundLimitHttpDeliveryIT {
    private static final String REFUND_ID = "refund-a02f07";
    private static final String REFUND_REQUEST_ID = "refund-request-a02f07";
    private static final String REFUND_EVIDENCE_ID = "refund-evidence-a02f07";
    private static final String PAYMENT_ID = "payment-a02f07";
    private static final String ORDER_ID = "order-a02f07";
    private static final String ALLOCATION_ID = "allocation-a02f07";
    private static final String OPERATION_ID = "operation-a02f07";
    private static final String MERCHANT_ID = "merchant-a02f07";
    private static final String TERMINAL_EVIDENCE_ID = "payment-evidence-a02f07";
    private static final String ACTIVE_ATTEMPT_ID = "payment-attempt-a02f07";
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

    private final TaskTemplate tasks;
    private final JdbcTaskRepository taskStore;
    private final TaskHandler handler;
    private final RefundBusinessEvents events;
    private final OrderCreationTransactions transactions;
    private final LimitCenterStub stub;
    private final JdbcTemplate jdbc;

    @Autowired
    RefundLimitHttpDeliveryIT(
            TaskTemplate tasks,
            JdbcTaskRepository taskStore,
            @Qualifier("restoreRefundLimit") TaskHandler handler,
            RefundBusinessEvents events,
            OrderCreationTransactions transactions,
            LimitCenterStub stub,
            JdbcTemplate jdbc) {
        this.tasks = tasks;
        this.taskStore = taskStore;
        this.handler = handler;
        this.events = events;
        this.transactions = transactions;
        this.stub = stub;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void resetStub() {
        stub.reset();
    }

    @AfterEach
    void verifyServerHandlers() {
        stub.releaseTimeout();
        stub.assertNoHandlerFailure();
    }

    @Test
    void disconnectAfterProcessingRetriesIdenticalCommandAndCompletesWithoutSuccessor() {
        stub.configure(FirstResponse.DISCONNECT, null);
        var initial = seedLimitTask();
        var first = claimFirst(initial);

        var failure = assertThrows(HttpCallException.class, () -> handler.handle(first.event()));
        var kind = failure.getKind();
        assertTrue(kind == HttpCallException.Kind.TRANSPORT || kind == HttpCallException.Kind.CONNECTION);
        assertEquals(0, stub.responses().size());
        failFirstAttempt(first, failure);

        failAndReclaim(initial, first);
    }

    @Test
    void readTimeoutRetriesIdenticalCommandAndCompletesWithoutSuccessor() {
        stub.configure(FirstResponse.TIMEOUT, null);
        var initial = seedLimitTask();
        var first = claimFirst(initial);

        var failure = timeoutFailure(first);
        assertEquals(HttpCallException.Kind.TIMEOUT, failure.getKind());
        assertEquals(0, stub.responses().size());
        failFirstAttempt(first, failure);

        failAndReclaim(initial, first);
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrongIdentity", "stalePaymentRefundVersion"})
    void rejectedHttp200AckRetriesIdenticalCommandAndCompletesWithoutSuccessor(String ackFault) {
        UnaryOperator<LimitRestoreDTO> corruption = corruption(ackFault);
        stub.configure(FirstResponse.HTTP_200, corruption);
        var initial = seedLimitTask();
        var first = claimFirst(initial);

        var failure = assertThrows(CommonException.class, () -> handler.handle(first.event()));
        assertSame(DEPENDENCY_UNAVAILABLE, failure.getResultCode());
        assertEquals(1, stub.responses().size());
        assertResponseJson(stub.responses().get(0), ServiceResult.success(corruption.apply(ACK)));
        failFirstAttempt(first, failure);

        failAndReclaim(initial, first);
    }

    private void failFirstAttempt(JdbcTaskRepository.Claim first, RuntimeException failure) {
        assertEquals(1, stub.requests().size());
        assertEquals(1, stub.appliedCount());
        assertTrue(taskStore.fail(first, failure));
    }

    private TaskExecution seedLimitTask() {
        transactions.writeLocal(() -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            events.restoreLimit(EVIDENCE);
            return true;
        });
        return transactions.readSnapshot(() -> {
            var task = tasks.find(RefundBusinessEvents.LIMIT_TASK, REFUND_ID).orElseThrow();
            assertEquals(RefundBusinessEvents.LIMIT_TASK, task.taskType());
            assertEquals(REFUND_ID, task.bizId());
            assertEquals(JsonUtil.toJson(EVIDENCE), task.payload());
            assertEquals(TaskStatus.PENDING, task.status());
            return task;
        });
    }

    private JdbcTaskRepository.Claim claimFirst(TaskExecution initial) {
        var claim = taskStore.claim(List.of(RefundBusinessEvents.LIMIT_TASK)).orElseThrow();
        assertClaim(initial, claim, initial.attempts() + 1);
        return claim;
    }

    private void assertClaim(TaskExecution initial, JdbcTaskRepository.Claim claim, int expectedAttempts) {
        assertEquals(RefundBusinessEvents.LIMIT_TASK, claim.event().taskType());
        assertEquals(initial.id(), claim.event().id());
        assertEquals(initial.bizId(), claim.event().bizId());
        assertEquals(initial.payload(), claim.event().payload());
        assertEquals(expectedAttempts, claim.event().attempts());
        assertEquals(TaskStatus.RUNNING, claim.event().status());
    }

    private void failAndReclaim(TaskExecution initial, JdbcTaskRepository.Claim first) {
        var pending = transactions.readSnapshot(
                () -> tasks.find(RefundBusinessEvents.LIMIT_TASK, REFUND_ID).orElseThrow());
        assertEquals(initial.id(), pending.id());
        assertEquals(initial.bizId(), pending.bizId());
        assertEquals(initial.payload(), pending.payload());
        assertEquals(TaskStatus.PENDING, pending.status());
        assertEquals(first.event().attempts(), pending.attempts());
        assertEquals(1, jdbc.update("""
                        UPDATE loadup_task
                        SET next_execute_at = clock_timestamp()::timestamp - INTERVAL '1 second'
                        WHERE id = ? AND task_type = ? AND biz_id = ? AND status = 'PENDING'
                        """, pending.id(), RefundBusinessEvents.LIMIT_TASK, REFUND_ID));

        var second = taskStore.claim(List.of(RefundBusinessEvents.LIMIT_TASK)).orElseThrow();
        assertClaim(initial, second, first.event().attempts() + 1);
        assertFalse(taskStore.complete(first));
        handle(second);
        assertTrue(taskStore.complete(second));

        var requests = stub.requests();
        assertEquals(2, requests.size());
        for (var request : requests) {
            assertEquals("POST", request.method());
            assertEquals(LimitCenterHttpService.RESTORE_REFUND_PATH, request.path());
            assertEquals("Bearer synthetic-service-token", request.authorization());
            assertTrue(request.contentType().startsWith("application/json"));
            assertTrue(request.accept().startsWith("application/json"));
            assertEquals(COMMAND, request.command());
            assertEquals(2_500L, request.command().refundAmountMinor());
            assertEquals(4_000L, request.command().cumulativePaymentRefundedMinor());
            assertEquals(
                    10_000L, request.command().financialEvidence().payment().amountMinor());
        }
        assertEquals(requests.get(0).rawBody(), requests.get(1).rawBody());
        assertEquals(EVIDENCE, requests.get(1).command().financialEvidence());
        assertEquals(1, stub.appliedCount());
        assertEquals(List.of(ACK), stub.storedAcks());
        assertResponseJson(stub.responses().getLast(), ServiceResult.success(ACK));

        transactions.readSnapshot(() -> {
            assertTrue(tasks.find(RefundBusinessEvents.LIMIT_TASK, REFUND_ID).isEmpty());
            assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM loadup_task", Long.class));
            return true;
        });
    }

    private void handle(JdbcTaskRepository.Claim claim) {
        try {
            handler.handle(claim.event());
        } catch (Exception failure) {
            throw new AssertionError("Retry handler failed", failure);
        }
    }

    private HttpCallException timeoutFailure(JdbcTaskRepository.Claim claim) {
        HttpCallException failure;
        try {
            failure = assertThrows(HttpCallException.class, () -> handler.handle(claim.event()));
            assertTrue(stub.awaitTimeoutBlocked(5, TimeUnit.SECONDS));
        } finally {
            stub.releaseTimeout();
        }
        assertTrue(stub.awaitTimeoutFinished(5, TimeUnit.SECONDS));
        return failure;
    }

    private static UnaryOperator<LimitRestoreDTO> corruption(String fault) {
        return switch (fault) {
            case "wrongIdentity" ->
                ack -> new LimitRestoreDTO(
                        ack.operationId(),
                        ack.paymentId(),
                        ack.refundId() + "-other",
                        ack.refundVersion(),
                        ack.businessEventId(),
                        ack.refundEvidenceId(),
                        ack.cumulativePaymentRefundedMinor(),
                        ack.verifiedPaymentRefundedMinor(),
                        ack.verifiedPaymentRefundVersion(),
                        ack.result(),
                        ack.restoredAmountMinor(),
                        ack.restoredPaymentCount());
            case "stalePaymentRefundVersion" ->
                ack -> new LimitRestoreDTO(
                        ack.operationId(),
                        ack.paymentId(),
                        ack.refundId(),
                        ack.refundVersion(),
                        ack.businessEventId(),
                        ack.refundEvidenceId(),
                        ack.cumulativePaymentRefundedMinor(),
                        ack.verifiedPaymentRefundedMinor(),
                        EVIDENCE.paymentRefundVersion() - 1,
                        ack.result(),
                        ack.restoredAmountMinor(),
                        ack.restoredPaymentCount());
            default -> throw new IllegalArgumentException("Unknown ack fault: " + fault);
        };
    }

    private static void assertResponseJson(String raw, ServiceResult<?> expected) {
        try {
            assertEquals(JSON.readTree(JSON.writeValueAsBytes(expected)), JSON.readTree(raw));
        } catch (Exception failure) {
            throw new AssertionError("Unable to compare response JSON", failure);
        }
    }

    private static byte[] responseBytes(Object response) {
        try {
            return JSON.writeValueAsBytes(response);
        } catch (Exception failure) {
            throw new IllegalStateException("Unable to serialize stub response", failure);
        }
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for stub", interrupted);
        }
    }

    enum FirstResponse {
        DISCONNECT,
        TIMEOUT,
        HTTP_200
    }

    record CapturedRequest(
            String method,
            String path,
            String authorization,
            String contentType,
            String accept,
            String rawBody,
            LimitRefundRestoreCommand command) {}

    record StoredRestore(LimitRefundRestoreCommand command, LimitRestoreDTO ack) {}

    static final class StubState {
        final AtomicInteger requestCount = new AtomicInteger();
        final AtomicInteger applied = new AtomicInteger();
        final List<CapturedRequest> requests = new CopyOnWriteArrayList<>();
        final List<String> responses = new CopyOnWriteArrayList<>();
        final Map<String, StoredRestore> stored = new ConcurrentHashMap<>();
        final CountDownLatch timeoutBlocked = new CountDownLatch(1);
        final CountDownLatch releaseTimeout = new CountDownLatch(1);
        final CountDownLatch timeoutFinished = new CountDownLatch(1);
        volatile FirstResponse firstResponse = FirstResponse.DISCONNECT;
        volatile UnaryOperator<LimitRestoreDTO> mutation = UnaryOperator.identity();
    }

    static final class LimitCenterStub implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor;
        private final AtomicReference<Throwable> handlerFailure = new AtomicReference<>();
        private final AtomicReference<StubState> state = new AtomicReference<>(new StubState());
        private final AtomicBoolean closed = new AtomicBoolean();

        LimitCenterStub() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            executor = Executors.newFixedThreadPool(4);
            server.setExecutor(executor);
            server.createContext(LimitCenterHttpService.RESTORE_REFUND_PATH, exchange -> {
                try {
                    handle(exchange);
                } catch (Throwable failure) {
                    handlerFailure.compareAndSet(null, failure);
                    exchange.close();
                }
            });
            try {
                server.start();
            } catch (RuntimeException failure) {
                stop();
                throw failure;
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void reset() {
            state.set(new StubState());
            handlerFailure.set(null);
        }

        void configure(FirstResponse response, UnaryOperator<LimitRestoreDTO> mutation) {
            var current = state.get();
            current.firstResponse = response;
            current.mutation = mutation == null ? UnaryOperator.identity() : mutation;
        }

        List<CapturedRequest> requests() {
            return List.copyOf(state.get().requests);
        }

        List<String> responses() {
            return List.copyOf(state.get().responses);
        }

        int appliedCount() {
            return state.get().applied.get();
        }

        List<LimitRestoreDTO> storedAcks() {
            return state.get().stored.values().stream().map(StoredRestore::ack).toList();
        }

        boolean awaitTimeoutBlocked(long timeout, TimeUnit unit) {
            try {
                return state.get().timeoutBlocked.await(timeout, unit);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while awaiting timeout blocker", interrupted);
            }
        }

        void releaseTimeout() {
            state.get().releaseTimeout.countDown();
        }

        boolean awaitTimeoutFinished(long timeout, TimeUnit unit) {
            try {
                return state.get().timeoutFinished.await(timeout, unit);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while awaiting timeout completion", interrupted);
            }
        }

        void assertNoHandlerFailure() {
            var failure = handlerFailure.get();
            if (failure != null) {
                throw new AssertionError("LimitCenter stub handler failed", failure);
            }
        }

        private void handle(HttpExchange exchange) throws IOException {
            var current = state.get();
            try (exchange) {
                String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                var command = JsonUtil.fromJson(raw, LimitRefundRestoreCommand.class);
                current.requests.add(new CapturedRequest(
                        exchange.getRequestMethod(),
                        exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        exchange.getRequestHeaders().getFirst("Content-Type"),
                        exchange.getRequestHeaders().getFirst("Accept"),
                        raw,
                        command));
                boolean first = current.requestCount.incrementAndGet() == 1;
                var stored = current.stored.computeIfAbsent(command.refundId(), key -> {
                    current.applied.incrementAndGet();
                    return new StoredRestore(command, ackFor(command));
                });
                if (!stored.command().equals(command)) {
                    throw new AssertionError("Retry changed the restore command");
                }
                if (!first) {
                    respond(current, exchange, stored.ack());
                    return;
                }
                switch (current.firstResponse) {
                    case DISCONNECT -> {
                        // Close the exchange without response headers to simulate a lost response.
                    }
                    case TIMEOUT -> {
                        current.timeoutBlocked.countDown();
                        try {
                            if (!await(current.releaseTimeout)) {
                                throw new IllegalStateException("Timed-out request was not released");
                            }
                        } finally {
                            current.timeoutFinished.countDown();
                        }
                    }
                    case HTTP_200 -> respond(current, exchange, current.mutation.apply(stored.ack()));
                }
            }
        }

        private static LimitRestoreDTO ackFor(LimitRefundRestoreCommand command) {
            var evidence = command.financialEvidence();
            return new LimitRestoreDTO(
                    command.operationId(),
                    command.paymentId(),
                    command.refundId(),
                    command.refundVersion(),
                    command.businessEventId(),
                    command.refundEvidenceId(),
                    command.cumulativePaymentRefundedMinor(),
                    command.cumulativePaymentRefundedMinor(),
                    evidence.paymentRefundVersion(),
                    LimitRestoreResult.RESTORED,
                    command.cumulativePaymentRefundedMinor(),
                    false);
        }

        private static void respond(StubState current, HttpExchange exchange, LimitRestoreDTO ack) throws IOException {
            var body = responseBytes(ServiceResult.success(ack));
            current.responses.add(new String(body, StandardCharsets.UTF_8));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            state.get().releaseTimeout.countDown();
            stop();
        }

        private void stop() {
            server.stop(0);
            executor.shutdownNow();
            try {
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("LimitCenter stub executor did not terminate");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while stopping LimitCenter stub", interrupted);
            }
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = PersistenceExceptionTranslationAutoConfiguration.class)
    @Import({OrderCreationTransactions.class, AcquireLimitHttpConfiguration.class})
    static class Application {
        @Bean
        RefundBusinessEvents refundBusinessEvents(TaskTemplate tasks, IdGenerator ids) {
            return new RefundBusinessEvents(tasks, ids, Clock.systemUTC());
        }

        @Bean
        TaskHandler restoreRefundLimit(LimitCenterHttpService limitCenter, HttpTemplate httpTemplate) {
            return new RefundBusinessTaskConfiguration()
                    .restoreRefundLimit(limitCenter, httpTemplate, Clock.systemUTC());
        }

        @Bean(destroyMethod = "close")
        LimitCenterStub limitCenterStub() throws IOException {
            return new LimitCenterStub();
        }

        @Bean(destroyMethod = "close")
        SimpleMeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }

        @Bean
        ServiceAccessTokens serviceAccessTokens() {
            return (service, audience) -> {
                assertEquals("acquire", service);
                assertEquals("limitcenter", audience);
                return "synthetic-service-token";
            };
        }

        @Bean(destroyMethod = "close")
        HttpTemplate httpTemplate(LimitCenterStub stub, SimpleMeterRegistry meterRegistry) {
            var target = new HttpProperties.Client(
                    URI.create(stub.baseUrl()),
                    true,
                    Duration.ofSeconds(1),
                    Duration.ofMillis(300),
                    Duration.ofMillis(200),
                    1,
                    1,
                    null,
                    null,
                    null,
                    null,
                    true,
                    null,
                    null,
                    null);
            return new HttpTemplate(
                    new HttpProperties(Map.of("limitcenter", target)),
                    RestClient::builder,
                    JSON,
                    null,
                    null,
                    meterRegistry);
        }
    }
}
