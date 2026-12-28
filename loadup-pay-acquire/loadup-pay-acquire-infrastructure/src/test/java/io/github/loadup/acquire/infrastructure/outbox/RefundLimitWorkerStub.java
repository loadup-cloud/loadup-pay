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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.contracts.payment.limit.LimitRestoreDTO;
import io.github.loadup.contracts.payment.limit.LimitRestoreResult;
import io.github.loadup.limitcenter.client.command.LimitRefundRestoreCommand;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import tools.jackson.databind.json.JsonMapper;

final class RefundLimitWorkerStub implements AutoCloseable {
    static final String REQUIRED_SCOPE = "pay:limit:refund:restore";
    static final String CLIENT_ID = "acquire.default.limitcenter";
    private static final String SERVICE_ID = "acquire";
    private static final String AUDIENCE = "limitcenter";
    private static final String TOKEN_PATH = "/oauth/token";
    private static final JsonMapper JSON =
            JsonUtil.customize(JsonMapper.builder()).build();
    private static final long ACK_WAIT_SECONDS = 30;

    private final String clientSecret = "f07-secret-" + UUID.randomUUID();
    private final byte[] signingKey = new byte[32];
    private final HttpServer server;
    private final ExecutorService executor;
    private final JwtDecoder jwtDecoder;
    private final AtomicReference<Throwable> handlerFailure = new AtomicReference<>();
    private final List<String> protocolViolations = new CopyOnWriteArrayList<>();
    private final List<String> issuedScopes = new CopyOnWriteArrayList<>();
    private final AtomicInteger tokenRequestCount = new AtomicInteger();
    private final List<ResourceAttempt> attempts = new CopyOnWriteArrayList<>();
    private final Map<String, StoredRestore> stored = new ConcurrentHashMap<>();
    private final AtomicInteger applied = new AtomicInteger();
    private final AtomicInteger requestSequence = new AtomicInteger();
    private final List<String> responses = new CopyOnWriteArrayList<>();
    private final Object storeLock = new Object();
    private final CountDownLatch firstAckBlocked = new CountDownLatch(1);
    private final CountDownLatch releaseFirstAck = new CountDownLatch(1);
    private final CountDownLatch secondAckBlocked = new CountDownLatch(1);
    private final CountDownLatch releaseSecondAck = new CountDownLatch(1);
    private volatile String grantedScope = REQUIRED_SCOPE;
    private volatile long tokenTtlSeconds = 60;
    private volatile boolean blockFirst;
    private volatile boolean blockSecond;
    private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();

    RefundLimitWorkerStub() throws IOException {
        new SecureRandom().nextBytes(signingKey);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newFixedThreadPool(6);
        server.setExecutor(executor);
        server.createContext(TOKEN_PATH, exchange -> {
            try {
                handleToken(exchange);
            } catch (Throwable failure) {
                handlerFailure.compareAndSet(null, failure);
                exchange.close();
            }
        });
        server.createContext(LimitCenterHttpService.RESTORE_REFUND_PATH, exchange -> {
            try {
                handleRestore(exchange);
            } catch (Throwable failure) {
                handlerFailure.compareAndSet(null, failure);
                exchange.close();
            }
        });
        try {
            server.start();
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(signingKey, "HmacSHA256"))
                    .build();
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(baseUrl()));
            jwtDecoder = decoder;
        } catch (RuntimeException failure) {
            stop();
            throw failure;
        }
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    String tokenUri() {
        return baseUrl() + TOKEN_PATH;
    }

    String clientSecret() {
        return clientSecret;
    }

    void issueScope(String scope) {
        this.grantedScope = scope;
    }

    void blockFirstAck() {
        this.blockFirst = true;
    }

    void blockSecondAck() {
        this.blockSecond = true;
    }

    int tokenRequestCount() {
        return tokenRequestCount.get();
    }

    List<String> issuedScopes() {
        return List.copyOf(issuedScopes);
    }

    List<ResourceAttempt> attempts() {
        return List.copyOf(attempts);
    }

    List<ResourceAttempt> validAttempts() {
        return attempts.stream().filter(attempt -> attempt.status() == 200).toList();
    }

    int appliedCount() {
        return applied.get();
    }

    List<LimitRestoreDTO> storedAcks() {
        return stored.values().stream().map(StoredRestore::ack).toList();
    }

    List<String> responses() {
        return List.copyOf(responses);
    }

    boolean isFirstAckBlocked() {
        return firstAckBlocked.getCount() == 0;
    }

    boolean isSecondAckBlocked() {
        return secondAckBlocked.getCount() == 0;
    }

    void releaseFirstAck() {
        releaseFirstAck.countDown();
    }

    void releaseSecondAck() {
        releaseSecondAck.countDown();
    }

    void assertHealthy() {
        var failure = handlerFailure.get();
        if (failure != null) {
            throw new AssertionError("LimitCenter stub handler failed", failure);
        }
        if (!protocolViolations.isEmpty()) {
            throw new AssertionError("LimitCenter stub protocol violations: " + protocolViolations);
        }
    }

    private void handleToken(HttpExchange exchange) throws IOException {
        tokenRequestCount.incrementAndGet();
        String method = exchange.getRequestMethod();
        String rawBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> form = parseForm(rawBody);
        if (!"POST".equals(method)) {
            rejectToken(exchange, "token endpoint requires POST");
            return;
        }
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        if (!validBasic(authorization)) {
            rejectToken(exchange, "token endpoint requires Basic acquire.default.limitcenter credentials");
            return;
        }
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null
                || !contentType.toLowerCase(java.util.Locale.ROOT).startsWith("application/x-www-form-urlencoded")) {
            rejectToken(exchange, "token endpoint requires form content type");
            return;
        }
        if (!"client_credentials".equals(form.get("grant_type"))) {
            rejectToken(exchange, "token endpoint requires client_credentials grant");
            return;
        }
        String scope = form.get("scope");
        if (scope == null || !scopeTokens(scope).equals(Set.of(REQUIRED_SCOPE))) {
            rejectToken(exchange, "token endpoint scope must be " + REQUIRED_SCOPE);
            return;
        }
        String issuedScope = grantedScope;
        String token = issueToken(issuedScope);
        issuedScopes.add(issuedScope);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("access_token", token);
        response.put("token_type", "Bearer");
        response.put("expires_in", tokenTtlSeconds);
        response.put("scope", issuedScope);
        respond(exchange, 200, bodyBytes(response));
    }

    private boolean validBasic(String authorization) {
        if (authorization == null || !authorization.startsWith("Basic ")) {
            return false;
        }
        String decoded;
        try {
            decoded = new String(
                    Base64.getDecoder()
                            .decode(authorization.substring("Basic ".length()).trim()),
                    StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        int separator = decoded.indexOf(':');
        if (separator < 0) {
            return false;
        }
        String user = decoded.substring(0, separator);
        String password = decoded.substring(separator + 1);
        return CLIENT_ID.equals(user)
                && MessageDigest.isEqual(
                        password.getBytes(StandardCharsets.UTF_8), clientSecret.getBytes(StandardCharsets.UTF_8));
    }

    private void rejectToken(HttpExchange exchange, String reason) throws IOException {
        protocolViolations.add(reason);
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("error", "invalid_request");
        error.put("error_description", reason);
        respond(exchange, 400, bodyBytes(error));
    }

    private String issueToken(String scope) {
        long now = Instant.now().getEpochSecond();
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", "HS256");
        header.put("typ", "JWT");
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", baseUrl());
        claims.put("aud", AUDIENCE);
        claims.put("sub", SERVICE_ID);
        claims.put("service_id", SERVICE_ID);
        claims.put("principal_type", "SERVICE");
        claims.put("token_use", "access");
        claims.put("scope", scope);
        claims.put("permissions", List.of(scope));
        claims.put("iat", now);
        claims.put("exp", now + tokenTtlSeconds);
        claims.put("jti", UUID.randomUUID().toString());
        String headerPart = base64Url(JsonUtil.toJson(header).getBytes(StandardCharsets.UTF_8));
        String payloadPart = base64Url(JsonUtil.toJson(claims).getBytes(StandardCharsets.UTF_8));
        String signingInput = headerPart + "." + payloadPart;
        String signature = base64Url(hmac(signingInput));
        return signingInput + "." + signature;
    }

    private void handleRestore(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String rawBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        if (!"POST".equals(method)) {
            attempts.add(new ResourceAttempt(method, exchange.getRequestURI().getPath(), null, rawBody, null, 405));
            respondError(exchange, 405, "method_not_allowed");
            return;
        }
        TokenCheck check = checkToken(authorization);
        if (check == TokenCheck.INVALID) {
            attempts.add(new ResourceAttempt(method, exchange.getRequestURI().getPath(), null, rawBody, null, 401));
            respondError(exchange, 401, "invalid_token");
            return;
        }
        if (check == TokenCheck.FORBIDDEN) {
            attempts.add(new ResourceAttempt(
                    method, exchange.getRequestURI().getPath(), tokenDigest(authorization), rawBody, null, 403));
            respondError(exchange, 403, "insufficient_scope");
            return;
        }
        LimitRefundRestoreCommand command;
        try {
            command = JsonUtil.fromJson(rawBody, LimitRefundRestoreCommand.class);
        } catch (RuntimeException invalidBody) {
            handlerFailure.compareAndSet(null, new AssertionError("Invalid restore payload", invalidBody));
            respondError(exchange, 400, "invalid_request");
            return;
        }
        LimitRestoreDTO ack;
        int index;
        synchronized (storeLock) {
            StoredRestore existing = stored.get(command.refundId());
            if (existing == null) {
                ack = ackFor(command);
                stored.put(command.refundId(), new StoredRestore(command, ack));
                applied.incrementAndGet();
            } else {
                if (!existing.command().equals(command)) {
                    handlerFailure.compareAndSet(null, new AssertionError("Retry changed the restore command"));
                    respondError(exchange, 409, "conflicting_command");
                    return;
                }
                ack = existing.ack();
            }
            index = requestSequence.incrementAndGet();
            attempts.add(new ResourceAttempt(
                    method, exchange.getRequestURI().getPath(), tokenDigest(authorization), rawBody, command, 200));
        }
        if (index == 1 && blockFirst) {
            firstAckBlocked.countDown();
            if (!awaitLatch(releaseFirstAck)) {
                throw new IllegalStateException("First ACK was not released in time");
            }
        }
        if (index == 2 && blockSecond) {
            secondAckBlocked.countDown();
            if (!awaitLatch(releaseSecondAck)) {
                throw new IllegalStateException("Second ACK was not released in time");
            }
        }
        byte[] body = bodyBytes(io.github.loadup.commons.result.ServiceResult.success(ack));
        responses.add(new String(body, StandardCharsets.UTF_8));
        try {
            respond(exchange, 200, body);
        } catch (IOException writeFailure) {
            if (index != 1) {
                throw writeFailure;
            }
        }
    }

    private TokenCheck checkToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return TokenCheck.INVALID;
        }
        String token = authorization.substring("Bearer ".length()).trim();
        if (token.isEmpty()) {
            return TokenCheck.INVALID;
        }
        try {
            Jwt jwt = jwtDecoder.decode(token);
            if (jwt.getExpiresAt() == null) {
                return TokenCheck.INVALID;
            }
            Instant issuedAt = jwt.getIssuedAt();
            if (issuedAt == null || issuedAt.isAfter(Instant.now().plusSeconds(60))) {
                return TokenCheck.INVALID;
            }
            if (!audienceMatches(jwt.getClaim("aud"))) {
                return TokenCheck.INVALID;
            }
            if (!SERVICE_ID.equals(jwt.getSubject())
                    || !SERVICE_ID.equals(jwt.getClaimAsString("service_id"))
                    || !"SERVICE".equals(jwt.getClaimAsString("principal_type"))
                    || !"access".equals(jwt.getClaimAsString("token_use"))) {
                return TokenCheck.INVALID;
            }
            Object permissions = jwt.getClaim("permissions");
            if (!(permissions instanceof Collection<?> values)) {
                return TokenCheck.INVALID;
            }
            if (!values.contains(REQUIRED_SCOPE)) {
                return TokenCheck.FORBIDDEN;
            }
            return TokenCheck.VALID;
        } catch (RuntimeException invalidToken) {
            return TokenCheck.INVALID;
        }
    }

    private static boolean audienceMatches(Object audience) {
        if (audience instanceof String value) {
            return AUDIENCE.equals(value);
        }
        if (audience instanceof Collection<?> values) {
            return values.contains(AUDIENCE);
        }
        return false;
    }

    private static String tokenDigest(String authorization) {
        String token = authorization.substring("Bearer ".length()).trim();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception failure) {
            throw new IllegalStateException("Unable to digest bearer token", failure);
        }
    }

    private static Set<String> scopeTokens(String scope) {
        Set<String> tokens = new HashSet<>();
        for (String token : scope.trim().split("\\s+")) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private byte[] hmac(String input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
            return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
        } catch (Exception failure) {
            throw new IllegalStateException("Unable to sign synthetic JWT", failure);
        }
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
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

    private static Map<String, String> parseForm(String raw) {
        Map<String, String> values = new LinkedHashMap<>();
        if (raw.isBlank()) {
            return values;
        }
        for (String pair : raw.split("&")) {
            int separator = pair.indexOf('=');
            String key = separator < 0 ? pair : pair.substring(0, separator);
            String value = separator < 0 ? "" : pair.substring(separator + 1);
            values.put(
                    URLDecoder.decode(key, StandardCharsets.UTF_8), URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return values;
    }

    private static byte[] bodyBytes(Object value) {
        try {
            return JSON.writeValueAsBytes(value);
        } catch (Exception failure) {
            throw new IllegalStateException("Unable to serialize stub response", failure);
        }
    }

    private static void respondError(HttpExchange exchange, int status, String error) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error);
        byte[] bytes = bodyBytes(body);
        try {
            respond(exchange, status, bytes);
        } catch (IOException writeFailure) {
            // Client may already be gone in fault scenarios.
        }
    }

    private static void respond(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try {
            exchange.getResponseBody().write(body);
        } finally {
            exchange.close();
        }
    }

    private static boolean awaitLatch(CountDownLatch latch) {
        try {
            return latch.await(ACK_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while awaiting ACK release", interrupted);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        releaseFirstAck.countDown();
        releaseSecondAck.countDown();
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

    private enum TokenCheck {
        VALID,
        INVALID,
        FORBIDDEN
    }

    record ResourceAttempt(
            String method,
            String path,
            String tokenDigest,
            String rawBody,
            LimitRefundRestoreCommand command,
            int status) {}

    private record StoredRestore(LimitRefundRestoreCommand command, LimitRestoreDTO ack) {}
}
