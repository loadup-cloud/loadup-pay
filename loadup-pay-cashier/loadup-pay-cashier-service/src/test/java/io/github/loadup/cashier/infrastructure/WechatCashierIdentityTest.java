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
package io.github.loadup.cashier.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.runtime.deployment.DeploymentIdentity;
import io.github.loadup.contracts.payment.PayerIdentityType;
import io.github.loadup.contracts.payment.PaymentBrand;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class WechatCashierIdentityTest {
    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final String APP_ID = "wx-test-app";
    private static final String SECRET = "synthetic-oauth-secret";
    private static final String ORIGIN = "https://cashier.example.test";
    private static final String PRODUCT = "alipay-sandbox";
    private static final String MERCHANT = "M1001";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static WechatCashierIdentity identity(
            String appId,
            String secret,
            String origin,
            String product,
            String deployment,
            WechatCashierIdentity.OAuth oauth,
            Instant now) {
        return new WechatCashierIdentity(
                appId,
                secret,
                origin,
                product,
                new DeploymentIdentity(deployment),
                oauth,
                JSON,
                Clock.fixed(now, ZoneOffset.UTC));
    }

    private static WechatCashierIdentity identity(WechatCashierIdentity.OAuth exchange) {
        return identity(APP_ID, SECRET, ORIGIN, PRODUCT, "local", exchange, NOW);
    }

    private static String stateOf(String url) {
        String query = URI.create(url).getRawQuery();
        for (String pair : query.split("&")) {
            String[] keyValue = pair.split("=", 2);
            if (keyValue[0].equals("state")) {
                return URLDecoder.decode(keyValue[1], StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("missing state");
    }

    private static HttpServletRequest request(String header, String... values) {
        var request = mock(HttpServletRequest.class);
        when(request.getHeaders(header)).thenAnswer(inv -> Collections.enumeration(Arrays.asList(values)));
        return request;
    }

    @Test
    void authorizeUrlBindsFixedOriginPathAppAndSignedState() {
        var identity = identity((app, secret, code, grant) -> new byte[0]);
        String url = identity.authorizeUrl(MERCHANT);
        var uri = URI.create(url);
        assertTrue(url.startsWith("https://open.weixin.qq.com/connect/oauth2/authorize?"));
        assertTrue(url.contains("appid=" + APP_ID));
        assertTrue(url.contains("response_type=code&scope=snsapi_base"));
        assertTrue(URLDecoder.decode(uri.getRawQuery(), StandardCharsets.UTF_8)
                .contains("redirect_uri=" + ORIGIN + "/collect?codeId=" + MERCHANT));
        String state = stateOf(url);
        identity.validateState(MERCHANT, state);
        assertThrows(CommonException.class, () -> identity.validateState("M2002", state));
        assertThrows(CommonException.class, () -> identity.validateState(MERCHANT, state + "x"));
    }

    @Test
    void stateRejectsWrongDeploymentProductAppAndExpiredWindow() {
        var oauth = (WechatCashierIdentity.OAuth) (a, s, c, g) -> new byte[0];
        String state = stateOf(identity((WechatCashierIdentity.OAuth) oauth).authorizeUrl(MERCHANT));
        assertThrows(
                CommonException.class,
                () -> identity(APP_ID, SECRET, ORIGIN, PRODUCT, "other", oauth, NOW)
                        .validateState(MERCHANT, state));
        assertThrows(
                CommonException.class,
                () -> identity(APP_ID, SECRET, ORIGIN, "other-product", "local", oauth, NOW)
                        .validateState(MERCHANT, state));
        assertThrows(
                CommonException.class,
                () -> identity("wx-other", SECRET, ORIGIN, PRODUCT, "local", oauth, NOW)
                        .validateState(MERCHANT, state));
        assertThrows(
                CommonException.class,
                () -> identity(APP_ID, SECRET, ORIGIN, PRODUCT, "local", oauth, NOW.plusSeconds(301))
                        .validateState(MERCHANT, state));
    }

    @Test
    void exchangeRunsOnceServerSideAndProducesAnOpaqueVerifiableTicket() {
        AtomicInteger calls = new AtomicInteger();
        var identity = identity((app, secret, code, grant) -> {
            calls.incrementAndGet();
            assertEquals(APP_ID, app);
            assertEquals(SECRET, secret);
            assertEquals("oauth-code", code);
            assertEquals("authorization_code", grant);
            return "{\"openid\":\"openid-123\",\"scope\":\"snsapi_base\"}".getBytes(StandardCharsets.UTF_8);
        });
        String state = stateOf(identity.authorizeUrl("store-code-A"));
        assertThrows(CommonException.class, () -> identity.exchange("store-code-B", "oauth-code", state, MERCHANT));
        String ticket = identity.exchange("store-code-A", "oauth-code", state, MERCHANT);
        assertEquals(1, calls.get());
        assertNotNull(ticket);
        assertFalse(ticket.contains("openid-123"));
        var request = request("X-Wechat-Ticket", ticket);
        assertTrue(identity.available(request));
        var resolved = identity.resolve(request);
        assertEquals(MERCHANT, resolved.merchantId());
        var identityResult = resolved.interaction();
        assertEquals(PaymentBrand.WECHAT, identityResult.channel());
        assertEquals("openid-123", identityResult.identifier());
        assertEquals(APP_ID, identityResult.appScope());
        assertEquals(PayerIdentityType.OPEN_ID, identityResult.identityType());
        assertThrows(CommonException.class, () -> identity.resolve(request("X-Wechat-Ticket", ticket, ticket)));
        assertFalse(identity.available(request("X-Wechat-Ticket", ticket + "tampered")));
        assertThrows(CommonException.class, () -> identity.resolve(request("X-Wechat-Ticket", "forged")));
    }

    @Test
    void ticketIsBoundToDeploymentProductAndAppAndExpires() {
        var exchange = (WechatCashierIdentity.OAuth)
                (app, secret, code, grant) -> "{\"openid\":\"openid-123\"}".getBytes(StandardCharsets.UTF_8);
        var identity = identity(exchange);
        String ticket = identity.exchange(MERCHANT, "oauth-code", stateOf(identity.authorizeUrl(MERCHANT)), MERCHANT);
        for (WechatCashierIdentity other : List.of(
                identity(APP_ID, SECRET, ORIGIN, PRODUCT, "other", exchange, NOW),
                identity(APP_ID, SECRET, ORIGIN, "other-product", "local", exchange, NOW),
                identity("wx-other", SECRET, ORIGIN, PRODUCT, "local", exchange, NOW),
                identity(APP_ID, SECRET, ORIGIN, PRODUCT, "local", exchange, NOW.plusSeconds(601)))) {
            assertFalse(other.available(request("X-Wechat-Ticket", ticket)));
            assertThrows(CommonException.class, () -> other.resolve(request("X-Wechat-Ticket", ticket)));
        }
    }

    @Test
    void exchangeRejectsProviderErrorsMalformedOpenIdAndIncompleteConfiguration() {
        var error = identity((app, secret, code, grant) ->
                "{\"errcode\":40029,\"errmsg\":\"invalid code\"}".getBytes(StandardCharsets.UTF_8));
        String state = stateOf(error.authorizeUrl(MERCHANT));
        assertThrows(CommonException.class, () -> error.exchange(MERCHANT, "oauth-code", state, MERCHANT));

        var malformed =
                identity((app, secret, code, grant) -> "{\"openid\":\"bad openid\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(
                CommonException.class,
                () -> malformed.exchange(MERCHANT, "oauth-code", stateOf(malformed.authorizeUrl(MERCHANT)), MERCHANT));

        var insecure = identity(
                APP_ID,
                SECRET,
                "http://cashier.example.test",
                PRODUCT,
                "local",
                (app, secret, code, grant) -> new byte[0],
                NOW);
        assertThrows(CommonException.class, () -> insecure.authorizeUrl(MERCHANT));
        var missing = identity("", SECRET, ORIGIN, PRODUCT, "local", (app, secret, code, grant) -> new byte[0], NOW);
        assertThrows(CommonException.class, () -> missing.authorizeUrl(MERCHANT));
    }
}
