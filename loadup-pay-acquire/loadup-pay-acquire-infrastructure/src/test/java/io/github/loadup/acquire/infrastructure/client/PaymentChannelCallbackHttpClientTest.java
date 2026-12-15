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
package io.github.loadup.acquire.infrastructure.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.components.http.HttpProperties;
import io.github.loadup.components.http.HttpTemplate;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

class PaymentChannelCallbackHttpClientTest {
    private static final byte[] PROVIDER_BODY = "{\"out_trade_no\":\"order-1\"}".getBytes(StandardCharsets.UTF_8);
    private static final Map<String, List<String>> PROVIDER_HEADERS = Map.of(
            "Wechatpay-Signature", List.of("synthetic-signature"), "Authorization", List.of("provider-auth-secret"));

    private static String path(String endpointRef, boolean refund) {
        return "/api/internal/v1/payment/channel-callbacks/" + endpointRef + (refund ? "/refund" : "");
    }

    private static Future<ChannelCallbackRelayAcknowledgement> submitRelay(
            ExecutorService worker, PaymentChannelCallbackHttpClient client) {
        return worker.submit(() -> {
            var acknowledgement = client.relay("wx-v1", false, "application/json", PROVIDER_HEADERS, PROVIDER_BODY);
            return new ChannelCallbackRelayAcknowledgement(
                    acknowledgement.status(), acknowledgement.contentType(), acknowledgement.body());
        });
    }

    private static void await(CountDownLatch latch, String description) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), description);
    }

    private static void respond(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, contentType);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private static String decodeField(String value) {
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static String encodeField(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private Fixture startFixture(
            HttpHandler handler, Duration readTimeout, int maxConnections, int maxConnectionsPerRoute)
            throws IOException {
        var handlerFailure = new AtomicReference<Throwable>();
        var meterRegistry = new SimpleMeterRegistry();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var serverExecutor = Executors.newFixedThreadPool(4);
        server.setExecutor(serverExecutor);
        server.createContext("/api/internal/v1/payment/channel-callbacks", exchange -> {
            try {
                handler.handle(exchange);
            } catch (Throwable failure) {
                handlerFailure.compareAndSet(null, failure);
                exchange.close();
            }
        });
        server.start();
        var target = new HttpProperties.Client(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                true,
                Duration.ofSeconds(1),
                readTimeout,
                Duration.ofMillis(200),
                maxConnections,
                maxConnectionsPerRoute,
                65_536,
                65_536L,
                null,
                null,
                true,
                null,
                null,
                Map.of(
                        "callback",
                        new HttpProperties.Operation(HttpMethod.POST, path("{endpointRef}", false), null),
                        "refund-callback",
                        new HttpProperties.Operation(HttpMethod.POST, path("{endpointRef}", true), null)));
        HttpTemplate http = null;
        try {
            http = new HttpTemplate(
                    new HttpProperties(Map.of("payment-callback", target)),
                    RestClient::builder,
                    JsonUtil.customize(JsonMapper.builder()).build(),
                    null,
                    null,
                    meterRegistry);
            var client = new PaymentChannelCallbackHttpClient(http, (service, audience) -> {
                assertEquals("acquire", service);
                assertEquals("payment", audience);
                return "synthetic-service-token";
            });
            return new Fixture(server, serverExecutor, http, meterRegistry, client, handlerFailure);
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

    @Test
    void relaySendsBoundedCallbackWithServiceIdentityAndPreservesNativeAcknowledgement() throws Exception {
        var method = new AtomicReference<String>();
        var requestPath = new AtomicReference<String>();
        var contentType = new AtomicReference<String>();
        var accept = new AtomicReference<String>();
        var authorization = new AtomicReference<String>();
        var metadataHeader = new AtomicReference<String>();
        var body = new AtomicReference<byte[]>();
        var requests = new AtomicInteger();
        byte[] response = "success".getBytes(StandardCharsets.UTF_8);
        try (var fixture = startFixture(
                exchange -> {
                    requests.incrementAndGet();
                    method.set(exchange.getRequestMethod());
                    requestPath.set(exchange.getRequestURI().getPath());
                    contentType.set(exchange.getRequestHeaders().getFirst(HttpHeaders.CONTENT_TYPE));
                    accept.set(exchange.getRequestHeaders().getFirst(HttpHeaders.ACCEPT));
                    authorization.set(exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION));
                    metadataHeader.set(exchange.getRequestHeaders()
                            .getFirst(PaymentChannelCallbackHttpClient.CALLBACK_METADATA_HEADER));
                    body.set(exchange.getRequestBody().readAllBytes());
                    respond(exchange, 200, "text/plain;charset=UTF-8", response);
                },
                Duration.ofSeconds(2),
                2,
                2)) {
            var acknowledgement = fixture.client()
                    .relay("wx-v1", false, "application/json;charset=UTF-8", PROVIDER_HEADERS, PROVIDER_BODY);

            assertEquals(200, acknowledgement.status());
            assertEquals("text/plain;charset=UTF-8", acknowledgement.contentType());
            assertArrayEquals(response, acknowledgement.body());
            assertEquals(1, requests.get());
            assertEquals("POST", method.get());
            assertEquals(path("wx-v1", false), requestPath.get());
            assertEquals("Bearer synthetic-service-token", authorization.get());
            assertEquals("application/octet-stream", contentType.get());
            assertEquals("*/*", accept.get());
            assertArrayEquals(PROVIDER_BODY, body.get());

            String metadata = metadataHeader.get();
            assertNotNull(metadata);
            String[] fields =
                    new String(Base64.getUrlDecoder().decode(metadata), StandardCharsets.US_ASCII).split("\\.");
            assertEquals("v1", fields[0]);
            assertEquals("application/json;charset=UTF-8", decodeField(fields[1]));
            List<String> rawFields = Arrays.asList(fields);
            assertTrue(rawFields.contains(encodeField("Wechatpay-Signature")));
            assertTrue(rawFields.contains(encodeField("synthetic-signature")));
            assertFalse(rawFields.contains(encodeField("provider-auth-secret")));
        }
    }

    @Test
    void refundRelayUsesItsDedicatedOperationAndPath() throws Exception {
        var requestPath = new AtomicReference<String>();
        byte[] response = "refund-ok".getBytes(StandardCharsets.UTF_8);
        try (var fixture = startFixture(
                exchange -> {
                    requestPath.set(exchange.getRequestURI().getPath());
                    respond(exchange, 200, "text/plain;charset=UTF-8", response);
                },
                Duration.ofSeconds(2),
                2,
                2)) {
            var acknowledgement =
                    fixture.client().relay("wx-v1", true, "application/json", PROVIDER_HEADERS, PROVIDER_BODY);
            assertEquals(200, acknowledgement.status());
            assertArrayEquals(response, acknowledgement.body());
            assertEquals(path("wx-v1", true), requestPath.get());
        }
    }

    @Test
    void readTimeoutReturns502WithoutRetryThenSameRelaySucceeds() throws Exception {
        var requests = new AtomicInteger();
        var firstReceived = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        byte[] response = "success".getBytes(StandardCharsets.UTF_8);
        try (var fixture = startFixture(
                exchange -> {
                    if (requests.incrementAndGet() == 1) {
                        exchange.getRequestBody().readAllBytes();
                        firstReceived.countDown();
                        try {
                            assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            exchange.close();
                            return;
                        }
                        try {
                            respond(exchange, 200, "text/plain;charset=UTF-8", response);
                        } catch (IOException expectedAfterTimeout) {
                            exchange.close();
                        }
                        return;
                    }
                    respond(exchange, 200, "text/plain;charset=UTF-8", response);
                },
                Duration.ofMillis(300),
                2,
                2)) {
            try {
                var failed =
                        fixture.client().relay("wx-v1", false, "application/json", PROVIDER_HEADERS, PROVIDER_BODY);
                await(firstReceived, "Payment callback request was not received");
                assertEquals(502, failed.status());
                assertEquals("callback relay unavailable", new String(failed.body(), StandardCharsets.UTF_8));
                assertEquals(1, requests.get());

                releaseFirst.countDown();
                var succeeded =
                        fixture.client().relay("wx-v1", false, "application/json", PROVIDER_HEADERS, PROVIDER_BODY);
                assertEquals(200, succeeded.status());
                assertArrayEquals(response, succeeded.body());
                assertEquals(2, requests.get());
            } finally {
                releaseFirst.countDown();
            }
        }
    }

    @Test
    void closedConnectionReturns502WithoutRetryThenSameRelaySucceeds() throws Exception {
        var requests = new AtomicInteger();
        byte[] response = "success".getBytes(StandardCharsets.UTF_8);
        try (var fixture = startFixture(
                exchange -> {
                    if (requests.incrementAndGet() == 1) {
                        exchange.getRequestBody().readAllBytes();
                        exchange.close();
                        return;
                    }
                    respond(exchange, 200, "text/plain;charset=UTF-8", response);
                },
                Duration.ofSeconds(2),
                2,
                2)) {
            var failed = fixture.client().relay("wx-v1", false, "application/json", PROVIDER_HEADERS, PROVIDER_BODY);
            assertEquals(502, failed.status());
            assertEquals(1, requests.get());

            var succeeded = fixture.client().relay("wx-v1", false, "application/json", PROVIDER_HEADERS, PROVIDER_BODY);
            assertEquals(200, succeeded.status());
            assertArrayEquals(response, succeeded.body());
            assertEquals(2, requests.get());
        }
    }

    @Test
    void non2xxPaymentResponseIsReturnedAsNon2xxWithoutRetry() throws Exception {
        var requests = new AtomicInteger();
        byte[] retry = "retry".getBytes(StandardCharsets.UTF_8);
        try (var fixture = startFixture(
                exchange -> {
                    requests.incrementAndGet();
                    respond(exchange, 503, "text/plain;charset=UTF-8", retry);
                },
                Duration.ofSeconds(2),
                2,
                2)) {
            var acknowledgement =
                    fixture.client().relay("wx-v1", false, "application/json", PROVIDER_HEADERS, PROVIDER_BODY);
            assertEquals(503, acknowledgement.status());
            assertEquals("text/plain;charset=UTF-8", acknowledgement.contentType());
            assertArrayEquals(retry, acknowledgement.body());
            assertEquals(1, requests.get());
        }
    }

    @Test
    void saturatedSingleConnectionPoolReturns502AfterAcquireTimeoutAndRecovers() throws Exception {
        var requests = new AtomicInteger();
        var firstReceived = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        byte[] response = "success".getBytes(StandardCharsets.UTF_8);
        try (var fixture = startFixture(
                exchange -> {
                    if (requests.incrementAndGet() == 1) {
                        exchange.getRequestBody().readAllBytes();
                        firstReceived.countDown();
                        try {
                            assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            exchange.close();
                            return;
                        }
                        respond(exchange, 200, "text/plain;charset=UTF-8", response);
                        return;
                    }
                    respond(exchange, 200, "text/plain;charset=UTF-8", response);
                },
                Duration.ofSeconds(2),
                1,
                1)) {
            var worker = Executors.newSingleThreadExecutor();
            Future<ChannelCallbackRelayAcknowledgement> first = null;
            try {
                first = submitRelay(worker, fixture.client());
                await(firstReceived, "first callback relay was not received");

                var blocked =
                        fixture.client().relay("wx-v1", false, "application/json", PROVIDER_HEADERS, PROVIDER_BODY);
                assertEquals(502, blocked.status());
                assertEquals(
                        1L,
                        fixture.meterRegistry()
                                .get("loadup.http.pool.acquire")
                                .tag("client", "payment-callback")
                                .tag("outcome", "timeout")
                                .timer()
                                .count());
                assertEquals(1, requests.get());

                releaseFirst.countDown();
                var firstAcknowledgement = first.get(5, TimeUnit.SECONDS);
                assertEquals(200, firstAcknowledgement.status());
                assertArrayEquals(response, firstAcknowledgement.body());

                var next = fixture.client().relay("wx-v1", false, "application/json", PROVIDER_HEADERS, PROVIDER_BODY);
                assertEquals(200, next.status());
                assertArrayEquals(response, next.body());
                assertEquals(2, requests.get());
                assertEquals(
                        0.0,
                        fixture.meterRegistry()
                                .get("loadup.http.pool.leased")
                                .tag("client", "payment-callback")
                                .gauge()
                                .value(),
                        0.0);
            } finally {
                releaseFirst.countDown();
                if (first != null) {
                    first.cancel(true);
                }
                worker.shutdownNow();
            }
        }
    }

    private record ChannelCallbackRelayAcknowledgement(int status, String contentType, byte[] body) {}

    private record Fixture(
            HttpServer server,
            ExecutorService serverExecutor,
            HttpTemplate http,
            SimpleMeterRegistry meterRegistry,
            PaymentChannelCallbackHttpClient client,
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
