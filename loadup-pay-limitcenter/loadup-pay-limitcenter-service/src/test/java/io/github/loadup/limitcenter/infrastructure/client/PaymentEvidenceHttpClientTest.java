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
package io.github.loadup.limitcenter.infrastructure.client;

import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.INVALID_STATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.FailureResponse;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpProperties;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.components.runtime.deployment.DeploymentIdentity;
import io.github.loadup.components.serviceauth.ServiceAccessTokens;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentSettlementFactsDTO;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.limitcenter.infrastructure.config.PaymentEvidenceProperties;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.payment.client.http.PaymentHttpService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PaymentEvidenceHttpClientTest {
    final JsonMapper mapper = JsonUtil.customize(JsonMapper.builder()).build();

    private PaymentSettlementFactsDTO facts(String paymentId, String operationId) {
        return new PaymentSettlementFactsDTO(
                new PaymentExecutionDTO(
                        paymentId,
                        "order-" + paymentId,
                        "allocation-" + paymentId,
                        100,
                        "CNY",
                        PaymentState.SUCCEEDED,
                        "attempt-1",
                        null,
                        "evidence-1",
                        2,
                        OffsetDateTime.parse("2026-12-16T10:00:00+08:00")),
                operationId,
                "merchant-1",
                false);
    }

    @Test
    void readsAuthoritativeFactsOverLoopbackHttpWithServiceTokenAndTypedQuery() throws Exception {
        var expected = facts("payment-1", "operation-1");
        var authorization = new AtomicReference<String>();
        var deployment = new AtomicReference<String>();
        var method = new AtomicReference<String>();
        var body = new AtomicReference<JsonNode>();
        var requests = new AtomicInteger();
        var response = mapper.writeValueAsBytes(ServiceResult.success(expected));
        try (var fixture = startFixture(Map.of(PaymentHttpService.FACTS_PATH, exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                deployment.set(exchange.getRequestHeaders().getFirst("X-Tenant-Code"));
                method.set(exchange.getRequestMethod());
                body.set(mapper.readTree(exchange.getRequestBody()));
                respondJson(exchange, response);
            }
        }))) {
            var actual = fixture.client().paymentFacts("payment-1");

            assertEquals(expected, actual);
            assertEquals(1, requests.get());
            assertEquals("Bearer synthetic-service-token", authorization.get());
            assertEquals("local", deployment.get());
            assertEquals("POST", method.get());
            assertEquals(mapper.readTree(mapper.writeValueAsBytes(new IdQuery("payment-1"))), body.get());
        }
    }

    @Test
    void mapsRemoteFailureAndTransportErrorToDependencyUnavailableWithoutLeakingDetail() throws Exception {
        var requests = new AtomicInteger();
        var failure = mapper.writeValueAsBytes(
                FailureResponse.of(PaymentResultCodeEnum.SNAPSHOT_INVALID, "synthetic-secret-detail"));
        assertTrue(new String(failure, StandardCharsets.UTF_8).contains("synthetic-secret-detail"));
        try (var fixture = startFixture(Map.of(PaymentHttpService.FACTS_PATH, exchange -> {
            try (exchange) {
                mapper.readTree(exchange.getRequestBody());
                requests.incrementAndGet();
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, failure.length);
                exchange.getResponseBody().write(failure);
            }
        }))) {
            var error =
                    assertThrows(CommonException.class, () -> fixture.client().paymentFacts("payment-1"));
            assertSame(DEPENDENCY_UNAVAILABLE, error.getResultCode());
            var remote = assertInstanceOf(RemoteBusinessException.class, error.getCause());
            assertEquals(PaymentResultCodeEnum.SNAPSHOT_INVALID.getCode(), remote.getRemoteCode());
            assertFalse(error.toString().contains("synthetic-secret-detail"));
            assertEquals(1, requests.get());
        }

        var unreachable = startFixture(Map.of());
        stopServer(unreachable.server(), unreachable.serverExecutor());
        try {
            var transportError = assertThrows(
                    HttpCallException.class, () -> unreachable.client().paymentFacts("payment-1"));
            assertSame(HttpCallException.Kind.CONNECTION, transportError.getKind());
        } finally {
            try (AutoCloseable registry = unreachable.meterRegistry()::close) {
                unreachable.http().close();
            }
        }
    }

    @Test
    void rejectsActiveTransactionBeforeMakingHttpCall() throws Exception {
        var requests = new AtomicInteger();
        var response = mapper.writeValueAsBytes(ServiceResult.success(facts("payment-1", "operation-1")));
        try (var fixture = startFixture(Map.of(PaymentHttpService.FACTS_PATH, exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                respondJson(exchange, response);
            }
        }))) {
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try {
                var error = assertThrows(
                        CommonException.class, () -> fixture.client().paymentFacts("payment-1"));
                assertSame(INVALID_STATE, error.getResultCode());
                assertEquals(0, requests.get());
            } finally {
                TransactionSynchronizationManager.setActualTransactionActive(false);
            }
        }
    }

    private TransportFixture startFixture(Map<String, HttpHandler> handlers) throws IOException {
        var handlerFailure = new AtomicReference<Throwable>();
        var meterRegistry = new SimpleMeterRegistry();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var serverExecutor = Executors.newFixedThreadPool(4);
        server.setExecutor(serverExecutor);
        handlers.forEach((path, handler) -> server.createContext(path, exchange -> {
            try {
                handler.handle(exchange);
            } catch (Throwable failure) {
                handlerFailure.compareAndSet(null, failure);
                exchange.close();
            }
        }));
        server.start();
        var target = new HttpProperties.Client(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                true,
                Duration.ofSeconds(1),
                Duration.ofSeconds(5),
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
        HttpTemplate http = null;
        try {
            http = new HttpTemplate(
                    new HttpProperties(Map.of("payment", target)),
                    RestClient::builder,
                    mapper,
                    null,
                    null,
                    meterRegistry,
                    "limitcenter",
                    new DeploymentIdentity("local"));
            ServiceAccessTokens tokens = (service, audience) -> {
                assertEquals("limitcenter", service);
                assertEquals("payment", audience);
                return "synthetic-service-token";
            };
            var proxy = new PaymentHttpConfiguration()
                    .paymentHttpService(http, tokens, new PaymentEvidenceProperties("limitcenter", "payment"));
            return new TransportFixture(
                    server, serverExecutor, http, meterRegistry, new PaymentEvidenceHttpClient(proxy), handlerFailure);
        } catch (RuntimeException failure) {
            try {
                try (AutoCloseable registry = meterRegistry::close) {
                    if (http != null) {
                        http.close();
                    }
                }
            } catch (Exception closeFailure) {
                failure.addSuppressed(closeFailure);
            } finally {
                stopServer(server, serverExecutor);
            }
            throw failure;
        }
    }

    private static void stopServer(HttpServer server, ExecutorService serverExecutor) {
        server.stop(0);
        serverExecutor.shutdownNow();
        try {
            if (!serverExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new AssertionError("HTTP server executor did not terminate");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while stopping HTTP server", interrupted);
        }
    }

    private static void respondJson(HttpExchange exchange, byte[] response) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        exchange.getResponseBody().write(response);
    }

    private record TransportFixture(
            HttpServer server,
            ExecutorService serverExecutor,
            HttpTemplate http,
            SimpleMeterRegistry meterRegistry,
            PaymentEvidenceHttpClient client,
            AtomicReference<Throwable> handlerFailure)
            implements AutoCloseable {
        @Override
        public void close() throws Exception {
            try (AutoCloseable registry = meterRegistry::close) {
                http.close();
            } finally {
                stopServer(server, serverExecutor);
            }
            var failure = handlerFailure.get();
            if (failure != null) {
                throw new AssertionError("HTTP server handler failed", failure);
            }
        }
    }
}
