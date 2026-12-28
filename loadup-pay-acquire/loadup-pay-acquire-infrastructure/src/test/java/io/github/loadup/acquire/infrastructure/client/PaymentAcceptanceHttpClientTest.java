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
package io.github.loadup.acquire.infrastructure.client;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.PAYMENT_EXPIRED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.loadup.acquire.app.port.PaymentAcceptanceRequest;
import io.github.loadup.acquire.infrastructure.config.PaymentTransportProperties;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.FailureResponse;
import io.github.loadup.commons.result.ResultCode;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpProperties;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.contracts.commercial.terms.AdmittedOrderTermsDTO;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentInputExpiryDTO;
import io.github.loadup.contracts.payment.PaymentInputExpiryDisposition;
import io.github.loadup.contracts.payment.PaymentInputLookupDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentSettlementFactsDTO;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.client.command.PaymentExecuteCommand;
import io.github.loadup.payment.client.command.PaymentInputExpireCommand;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.payment.client.http.PaymentHttpService;
import io.github.loadup.payment.client.query.PaymentInputLookupQuery;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PaymentAcceptanceHttpClientTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-10-22T04:00:00Z"), ZoneId.systemDefault());
    final JsonMapper mapper = JsonUtil.customize(JsonMapper.builder()).build();
    final PaymentAcceptanceRequest request = acceptanceRequest("payment");
    final PaymentHttpService paymentHttp = mock(PaymentHttpService.class);
    final HttpTemplate template = mock(HttpTemplate.class);

    PaymentAcceptanceHttpClient client;

    private static PaymentAcceptanceRequest acceptanceRequest(String paymentId) {
        return new PaymentAcceptanceRequest(
                paymentId,
                "order",
                "allocation",
                "admission",
                "merchant",
                100,
                "CNY",
                "a".repeat(64),
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
                null,
                null,
                "subject",
                OffsetDateTime.now(Clock.systemUTC()));
    }

    private static final Duration ACQUIRE_TIMEOUT = Duration.ofMillis(200);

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
                ACQUIRE_TIMEOUT,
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
                    meterRegistry);
            var proxy = new PaymentHttpConfiguration()
                    .paymentHttpService(
                            http,
                            (service, audience) -> {
                                assertEquals("acquire", service);
                                assertEquals("payment", audience);
                                return "synthetic-service-token";
                            },
                            new PaymentTransportProperties("acquire", "payment"));
            return new TransportFixture(
                    server,
                    serverExecutor,
                    http,
                    meterRegistry,
                    new PaymentAcceptanceHttpClient(proxy, http),
                    handlerFailure);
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

    private HttpHandler detailHandler(byte[] response, AtomicInteger requests, AtomicReference<JsonNode> body) {
        return exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                body.set(mapper.readTree(exchange.getRequestBody()));
                respondJson(exchange, response);
            }
        };
    }

    private record TransportFixture(
            HttpServer server,
            ExecutorService serverExecutor,
            HttpTemplate http,
            SimpleMeterRegistry meterRegistry,
            PaymentAcceptanceHttpClient client,
            AtomicReference<Throwable> handlerFailure)
            implements AutoCloseable {
        @Override
        public void close() throws Exception {
            try (AutoCloseable registry = meterRegistry::close) {
                http.close();
            } finally {
                stopServer(server, serverExecutor);
            }
            assertNoHandlerFailure();
        }

        private void assertNoHandlerFailure() {
            var failure = handlerFailure.get();
            if (failure != null) {
                throw new AssertionError("HTTP server handler failed", failure);
            }
        }
    }

    private static RuntimeException remoteFailure(String code) {
        return remoteFailure(code, DEPENDENCY_UNAVAILABLE);
    }

    private static RuntimeException remoteFailure(String code, ResultCode localCode) {
        return new RemoteBusinessException(code, localCode);
    }

    @BeforeEach
    void setup() {
        doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get())
                .when(template)
                .withDeadline(any(), any());
        client = new PaymentAcceptanceHttpClient(paymentHttp, template);
        doReturn(ServiceResult.success(acceptedPayment())).when(paymentHttp).accept(any());
    }

    @Test
    void boundsEachPaymentCallByTheCallerDeadlineAndPreservesTimeoutClassification() {
        client.accept(request);
        verify(template).withDeadline(eq(Duration.ofSeconds(8)), any());
        doThrow(new HttpCallException(HttpCallException.Kind.TIMEOUT))
                .when(template)
                .withDeadline(any(), any());
        var failure = assertThrows(HttpCallException.class, () -> client.detail("payment"));
        assertSame(HttpCallException.Kind.TIMEOUT, failure.getKind());
    }

    private PaymentExecutionDTO acceptedPayment() {
        return new PaymentExecutionDTO(
                "payment",
                "order",
                "allocation",
                100,
                "CNY",
                PaymentState.INIT,
                null,
                null,
                null,
                0,
                OffsetDateTime.now(clock));
    }

    @Test
    void namedPaymentClientSendsTheOriginalAcceptanceContract() throws Exception {
        var admission = new AdmittedOrderTermsDTO(
                "admission", "order", "merchant", 1200, "CNY", "contract", 1, 2, "snapshot", "b".repeat(64), null);
        var deadline = OffsetDateTime.parse("2030-01-01T00:00:00+08:00");
        var expected = new PaymentExecuteCommand(
                "payment",
                "order",
                "allocation",
                "admission",
                "merchant",
                100,
                "CNY",
                "a".repeat(64),
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
                "prepared-input",
                admission,
                "subject",
                deadline);
        var local = new PaymentAcceptanceRequest(
                "payment",
                "order",
                "allocation",
                "admission",
                "merchant",
                100,
                "CNY",
                "a".repeat(64),
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
                "prepared-input",
                admission,
                "subject",
                deadline);
        var authorization = new AtomicReference<String>();
        var method = new AtomicReference<String>();
        var body = new AtomicReference<JsonNode>();
        byte[] response = mapper.writeValueAsBytes(ServiceResult.success(acceptedPayment()));
        try (var fixture = startFixture(Map.of(PaymentHttpService.ACCEPT_PATH, request -> {
            try (request) {
                authorization.set(request.getRequestHeaders().getFirst("Authorization"));
                method.set(request.getRequestMethod());
                body.set(mapper.readTree(request.getRequestBody()));
                respondJson(request, response);
            }
        }))) {
            assertEquals("payment", fixture.client().accept(local).paymentId());
            assertEquals("Bearer synthetic-service-token", authorization.get());
            assertEquals("POST", method.get());
            assertEquals(mapper.readTree(mapper.writeValueAsBytes(expected)), body.get());
        }
    }

    @Test
    void closedConnectionAfterAcceptPostIsUnavailableThenSameIdentityDetailSucceeds() throws Exception {
        var acceptPosts = new AtomicInteger();
        var acceptMethod = new AtomicReference<String>();
        var acceptPaymentId = new AtomicReference<String>();
        var detailPosts = new AtomicInteger();
        var detailBody = new AtomicReference<JsonNode>();
        byte[] detailResponse = mapper.writeValueAsBytes(ServiceResult.success(acceptedPayment()));
        try (var fixture = startFixture(Map.of(
                PaymentHttpService.ACCEPT_PATH,
                exchange -> {
                    try (exchange) {
                        acceptMethod.set(exchange.getRequestMethod());
                        acceptPaymentId.set(mapper.readTree(exchange.getRequestBody())
                                .path("paymentId")
                                .asString());
                        acceptPosts.incrementAndGet();
                    }
                },
                PaymentHttpService.DETAIL_PATH,
                detailHandler(detailResponse, detailPosts, detailBody)))) {
            var failure =
                    assertThrows(HttpCallException.class, () -> fixture.client().accept(request));
            assertSame(HttpCallException.Kind.TRANSPORT, failure.getKind());
            assertEquals(1, acceptPosts.get());
            assertEquals("POST", acceptMethod.get());
            assertEquals("payment", acceptPaymentId.get());

            var detail = fixture.client().detail("payment");
            assertEquals("payment", detail.paymentId());
            assertEquals(1, detailPosts.get());
            assertEquals(mapper.readTree(mapper.writeValueAsBytes(new IdQuery("payment"))), detailBody.get());
            assertEquals("payment", detailBody.get().get("id").asString());
            assertEquals(detailBody.get().get("id").asString(), acceptPaymentId.get());
            assertEquals(1, acceptPosts.get());
        }
    }

    @Test
    void saturatedSingleConnectionPoolFailsSecondAcceptAfterAcquireTimeoutAndReturnsForDetail() throws Exception {
        var acceptReceived = new CountDownLatch(1);
        var releaseFirstAccept = new CountDownLatch(1);
        var acceptRequests = new AtomicInteger();
        var acceptPaymentId = new AtomicReference<String>();
        var detailRequests = new AtomicInteger();
        var detailBody = new AtomicReference<JsonNode>();
        byte[] response = mapper.writeValueAsBytes(ServiceResult.success(acceptedPayment()));
        try (var fixture = startFixture(Map.of(
                PaymentHttpService.ACCEPT_PATH,
                exchange -> {
                    try (exchange) {
                        var body = mapper.readTree(exchange.getRequestBody());
                        acceptRequests.incrementAndGet();
                        acceptPaymentId.set(body.path("paymentId").asString());
                        acceptReceived.countDown();
                        try {
                            if (!releaseFirstAccept.await(5, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("first acceptance was not released");
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IOException("interrupted while waiting to release first acceptance", interrupted);
                        }
                        respondJson(exchange, response);
                    }
                },
                PaymentHttpService.DETAIL_PATH,
                detailHandler(response, detailRequests, detailBody)))) {
            var worker = Executors.newSingleThreadExecutor();
            Future<PaymentExecutionDTO> firstAccept = null;
            try {
                firstAccept = worker.submit(() -> fixture.client().accept(request));
                assertTrue(acceptReceived.await(5, TimeUnit.SECONDS));

                var blocked = assertThrows(
                        HttpCallException.class, () -> fixture.client().accept(acceptanceRequest("payment-2")));
                assertSame(HttpCallException.Kind.TIMEOUT, blocked.getKind());
                assertEquals(
                        1L,
                        fixture.meterRegistry()
                                .get("loadup.http.pool.acquire")
                                .tag("client", "payment")
                                .tag("outcome", "timeout")
                                .timer()
                                .count());
                assertEquals(1, acceptRequests.get());
                assertEquals("payment", acceptPaymentId.get());

                releaseFirstAccept.countDown();
                assertEquals("payment", firstAccept.get(5, TimeUnit.SECONDS).paymentId());

                var detail = fixture.client().detail("payment");
                assertEquals("payment", detail.paymentId());
                assertEquals(1, detailRequests.get());
                assertEquals(mapper.readTree(mapper.writeValueAsBytes(new IdQuery("payment"))), detailBody.get());
                assertEquals("payment", detailBody.get().get("id").asString());
                assertEquals(1, acceptRequests.get());
                assertEquals(
                        0.0,
                        fixture.meterRegistry()
                                .get("loadup.http.pool.leased")
                                .tag("client", "payment")
                                .gauge()
                                .value(),
                        0.0);
            } finally {
                releaseFirstAccept.countDown();
                if (firstAccept != null) {
                    firstAccept.cancel(true);
                }
                worker.shutdownNow();
            }
        }
    }

    @Test
    void http200WhitelistedPaymentRejectionMapsLocallyOnceWithoutLeakingRemoteDetail() throws Exception {
        var acceptPosts = new AtomicInteger();
        var acceptMethod = new AtomicReference<String>();
        byte[] rejection = mapper.writeValueAsBytes(
                FailureResponse.of(PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT, "synthetic-secret-trace"));
        assertTrue(new String(rejection, StandardCharsets.UTF_8).contains("synthetic-secret-trace"));
        try (var fixture = startFixture(Map.of(PaymentHttpService.ACCEPT_PATH, exchange -> {
            try (exchange) {
                acceptMethod.set(exchange.getRequestMethod());
                mapper.readTree(exchange.getRequestBody());
                acceptPosts.incrementAndGet();
                respondJson(exchange, rejection);
            }
        }))) {
            var failure =
                    assertThrows(CommonException.class, () -> fixture.client().accept(request));
            assertSame(IDEMPOTENCY_CONFLICT, failure.getResultCode());
            assertInstanceOf(RemoteBusinessException.class, failure.getCause());
            assertFalse(failure.toString().contains("synthetic-secret-trace"));
            assertEquals(1, acceptPosts.get());
            assertEquals("POST", acceptMethod.get());
        }
    }

    @Test
    void detailAndOutcomeUseTheTypedIdQuery() {
        var execution = new PaymentExecutionDTO(
                "payment",
                "order",
                "allocation",
                100,
                "CNY",
                PaymentState.INIT,
                null,
                null,
                null,
                0,
                OffsetDateTime.now(clock));
        doReturn(ServiceResult.success(execution)).when(paymentHttp).detail(any());
        assertEquals("payment", client.detail("payment").paymentId());
        verify(paymentHttp).detail(eq(new IdQuery("payment")));
    }

    @Test
    void eventAuthorityUsesTheRichFactsOperationInsteadOfDiscardingOperationAndPayee() {
        var payment = new PaymentExecutionDTO(
                "payment",
                "order",
                "allocation",
                100,
                "CNY",
                PaymentState.SUCCEEDED,
                "attempt",
                null,
                "proof",
                2,
                OffsetDateTime.now(clock));
        doReturn(ServiceResult.success(new PaymentSettlementFactsDTO(payment, "operation", "merchant", false)))
                .when(paymentHttp)
                .facts(any());
        var facts = client.facts("payment");
        assertEquals("operation", facts.limitOperationId());
        assertEquals("merchant", facts.payeeMerchantId());
    }

    @Test
    void remoteBusinessAndTransportFailuresCannotMasqueradeAsAcceptance() {
        doThrow(remoteFailure(ACTION_FORBIDDEN.getCode()))
                .doThrow(new IllegalArgumentException("synthetic-secret"))
                .when(paymentHttp)
                .accept(any());
        var remote = assertThrows(CommonException.class, () -> client.accept(request));
        assertSame(DEPENDENCY_UNAVAILABLE, remote.getResultCode());
        assertInstanceOf(RemoteBusinessException.class, remote.getCause());
        var transport = assertThrows(CommonException.class, () -> client.accept(request));
        assertSame(DEPENDENCY_UNAVAILABLE, transport.getResultCode());
        assertInstanceOf(IllegalArgumentException.class, transport.getCause());
        assertFalse(transport.toString().contains("synthetic-secret"));
    }

    @Test
    void paymentDeadlineRejectionStaysDistinctFromTransportFailure() {
        doThrow(remoteFailure("PAYMENT_EXPIRED", PAYMENT_EXPIRED))
                .when(paymentHttp)
                .accept(any());
        var failure = assertThrows(CommonException.class, () -> client.accept(request));
        assertSame(PAYMENT_EXPIRED, failure.getResultCode());
        assertInstanceOf(RemoteBusinessException.class, failure.getCause());
        verify(paymentHttp, times(1)).accept(any());
    }

    @Test
    void aTimedOutAcceptanceIsUnavailableAndIsNotRetried() {
        doThrow(new HttpCallException(HttpCallException.Kind.TIMEOUT))
                .when(paymentHttp)
                .accept(any());
        var failure = assertThrows(HttpCallException.class, () -> client.accept(request));
        assertSame(HttpCallException.Kind.TIMEOUT, failure.getKind());
        verify(paymentHttp, times(1)).accept(any());
    }

    @Test
    void anUnknownRemoteOutcomeIsUnavailableRatherThanAnAcceptance() {
        doThrow(remoteFailure(PaymentResultCodeEnum.OUTCOME_UNKNOWN.getCode()))
                .when(paymentHttp)
                .accept(any());
        var failure = assertThrows(CommonException.class, () -> client.accept(request));
        assertSame(DEPENDENCY_UNAVAILABLE, failure.getResultCode());
        var remote = assertInstanceOf(RemoteBusinessException.class, failure.getCause());
        assertEquals(PaymentResultCodeEnum.OUTCOME_UNKNOWN.getCode(), remote.getRemoteCode());
        verify(paymentHttp, times(1)).accept(any());
    }

    @Test
    void outerTransactionsAreRejectedBeforeAnyNetworkRequest() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> client.accept(request))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(paymentHttp);
    }

    @Test
    void inputLookupUsesTypedHttpAndNeverTreatsTransportFailureAsInputAbsence() {
        var query = new PaymentInputLookupQuery(
                "payment",
                "order",
                "allocation",
                "merchant",
                100L,
                "CNY",
                "action",
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5));
        var absent = new PaymentInputLookupDTO(false, null);
        doReturn(ServiceResult.success(new PaymentInputLookupDTO(false, null)))
                .when(paymentHttp)
                .inputLookup(any());
        assertEquals(absent, client.lookupInput(query));
        var remoteQuery = ArgumentCaptor.forClass(PaymentInputLookupQuery.class);
        verify(paymentHttp).inputLookup(remoteQuery.capture());
        assertEquals(query.paymentId(), remoteQuery.getValue().paymentId());
        assertEquals(query.allocationId(), remoteQuery.getValue().allocationId());
        doThrow(remoteFailure("PAYMENT_NOT_FOUND")).when(paymentHttp).inputLookup(any());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> client.lookupInput(query))
                        .getResultCode());
        doThrow(remoteFailure("PAYMENT_IDEMPOTENCY_CONFLICT", IDEMPOTENCY_CONFLICT))
                .when(paymentHttp)
                .inputLookup(any());
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> client.lookupInput(query))
                        .getResultCode());
    }

    @Test
    void inputExpiryUsesItsTypedOperationAndFailureNeverFabricatesAClosure() {
        var expire = new PaymentInputExpireCommand(
                "input-ref",
                "payment",
                "order",
                "allocation",
                "merchant",
                100,
                "CNY",
                "action",
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5));
        var active = new PaymentInputExpiryDTO("payment", "order", PaymentInputExpiryDisposition.INPUT_ACTIVE, null);
        doReturn(ServiceResult.success(new PaymentInputExpiryDTO(
                        "payment", "order", PaymentInputExpiryDisposition.INPUT_ACTIVE, null)))
                .when(paymentHttp)
                .inputExpire(any());
        assertEquals(active, client.expireInput(expire));
        var remoteExpire = ArgumentCaptor.forClass(PaymentInputExpireCommand.class);
        verify(paymentHttp).inputExpire(remoteExpire.capture());
        assertEquals("input-ref", remoteExpire.getValue().inputRef());
        assertEquals("payment", remoteExpire.getValue().paymentId());
        doThrow(remoteFailure("PAYMENT_NOT_FOUND")).when(paymentHttp).inputExpire(any());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> client.expireInput(expire))
                        .getResultCode());
        doThrow(remoteFailure("PAYMENT_IDEMPOTENCY_CONFLICT", IDEMPOTENCY_CONFLICT))
                .when(paymentHttp)
                .inputExpire(any());
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> client.expireInput(expire))
                        .getResultCode());
    }
}
