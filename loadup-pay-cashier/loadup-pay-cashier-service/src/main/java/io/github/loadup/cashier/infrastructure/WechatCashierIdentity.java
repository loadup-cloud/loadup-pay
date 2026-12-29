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

import static io.github.loadup.cashier.client.error.CashierResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.cashier.client.error.CashierResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.runtime.deadline.DeadlineContext;
import io.github.loadup.components.runtime.deployment.DeploymentIdentity;
import io.github.loadup.contracts.payment.ChannelIdentityInteractionDTO;
import io.github.loadup.contracts.payment.PayerIdentityType;
import io.github.loadup.contracts.payment.PaymentBrand;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class WechatCashierIdentity {
    public interface OAuth {
        @GetExchange("/sns/oauth2/access_token")
        byte[] exchange(
                @RequestParam("appid") String appId,
                @RequestParam("secret") String secret,
                @RequestParam("code") String code,
                @RequestParam("grant_type") String grant);
    }

    record Resolved(String merchantId, ChannelIdentityInteractionDTO interaction) {}

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String AUTHORIZE_ENDPOINT = "https://open.weixin.qq.com/connect/oauth2/authorize";
    private static final String REDIRECT_PATH = "/collect";
    private static final Pattern ORIGIN = Pattern.compile("https://[A-Za-z0-9.-]+(?::[0-9]{1,5})?");
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final Pattern TICKET = Pattern.compile("[A-Za-z0-9_-]{1,1024}");
    private static final Pattern APP_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final Pattern OPEN_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final Pattern VALUE = Pattern.compile("[!-~]{1,256}");
    private static final Duration STATE_TTL = Duration.ofMinutes(5);
    private static final Duration TICKET_TTL = Duration.ofMinutes(10);
    private static final long MIN_EXTERNAL_BUDGET_MILLIS = 250;

    private final String appId;
    private final String secret;
    private final String publicOrigin;
    private final String productId;
    private final DeploymentIdentity deployment;
    private final OAuth oauth;
    private final JsonMapper mapper;
    private final Clock clock;
    private final byte[] stateKey;
    private final byte[] ticketKey;

    @Autowired
    public WechatCashierIdentity(
            @Value("${CASHIER_WECHAT_OAUTH_APP_ID:}") String appId,
            @Value("${CASHIER_WECHAT_OAUTH_SECRET:}") String secret,
            @Value("${CASHIER_PUBLIC_ORIGIN:}") String publicOrigin,
            @Value("${STATIC_QR_PRODUCT_ID:}") String productId,
            DeploymentIdentity deployment,
            HttpTemplate http,
            JsonMapper mapper) {
        this(
                appId,
                secret,
                publicOrigin,
                productId,
                deployment,
                http.serviceClient("wechat-oauth", OAuth.class),
                mapper,
                Clock.systemUTC());
    }

    WechatCashierIdentity(
            String appId,
            String secret,
            String publicOrigin,
            String productId,
            DeploymentIdentity deployment,
            OAuth oauth,
            JsonMapper mapper,
            Clock clock) {
        this.appId = appId == null ? "" : appId.trim();
        this.secret = secret == null ? "" : secret;
        this.publicOrigin = validOrigin(publicOrigin) ? publicOrigin : "";
        this.productId = productId == null ? "" : productId.trim();
        this.deployment = deployment;
        this.oauth = oauth;
        this.mapper = mapper;
        this.clock = clock;
        this.stateKey = deriveKey("loadup-cashier-wechat-state-v1");
        this.ticketKey = deriveKey("loadup-cashier-wechat-ticket-v2");
    }

    private static boolean validOrigin(String value) {
        if (value == null || !ORIGIN.matcher(value).matches()) return false;
        try {
            URI uri = URI.create(value);
            return "https".equals(uri.getScheme())
                    && uri.getHost() != null
                    && !uri.getHost().isBlank()
                    && uri.getRawUserInfo() == null
                    && uri.getRawPath().isEmpty()
                    && uri.getRawQuery() == null
                    && uri.getRawFragment() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private byte[] deriveKey(String purpose) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(purpose.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(secret.getBytes(StandardCharsets.UTF_8));
            return digest.digest();
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    boolean configured() {
        return APP_ID.matcher(appId).matches()
                && !secret.isBlank()
                && !publicOrigin.isBlank()
                && deployment != null
                && !deployment.isBlank()
                && !productId.isBlank()
                && VALUE.matcher(productId).matches()
                && VALUE.matcher(deployment.code()).matches();
    }

    private boolean bindingValid(String merchantId, String candidateAppId, String candidateProductId) {
        return deployment != null
                && merchantId != null
                && !merchantId.isBlank()
                && merchantId.length() <= 64
                && !merchantId.chars().anyMatch(Character::isISOControl)
                && appId.equals(candidateAppId)
                && productId.equals(candidateProductId);
    }

    String authorizeUrl(String merchantId) {
        if (!configured() || !bindingValid(merchantId, appId, productId)) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        String state = issueState(merchantId);
        String redirect = publicOrigin + REDIRECT_PATH + "?merchantId=" + encode(merchantId);
        return AUTHORIZE_ENDPOINT + "?appid=" + encode(appId) + "&redirect_uri=" + encode(redirect)
                + "&response_type=code&scope=snsapi_base&state=" + encode(state) + "#wechat_redirect";
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HMAC unavailable");
        }
    }

    private static byte[] field(byte[] key, String label, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(label.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            return Arrays.copyOf(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)), 8);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HMAC unavailable");
        }
    }

    private static String base64(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static byte[] unbase64(String value) {
        try {
            return Base64.getUrlDecoder().decode(value);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static int writeSeconds(ByteBuffer buffer, long seconds) {
        if (seconds < 0 || seconds > 0xffffffffL) throw new IllegalStateException("Clock out of range");
        buffer.putInt((int) seconds);
        return (int) seconds;
    }

    private String issueState(String merchantId) {
        long now = clock.instant().getEpochSecond();
        byte[] nonce = new byte[8];
        RANDOM.nextBytes(nonce);
        ByteBuffer data = ByteBuffer.allocate(57);
        data.put((byte) 1);
        writeSeconds(data, now);
        writeSeconds(data, now + STATE_TTL.toSeconds());
        data.put(nonce);
        data.put(field(stateKey, "deployment", deployment.code()));
        data.put(field(stateKey, "entry", "collect"));
        data.put(field(stateKey, "merchant", merchantId));
        data.put(field(stateKey, "product", productId));
        data.put(field(stateKey, "app", appId));
        byte[] payload = data.array();
        byte[] tag = Arrays.copyOf(hmac(stateKey, payload), 16);
        byte[] state = new byte[payload.length + tag.length];
        System.arraycopy(payload, 0, state, 0, payload.length);
        System.arraycopy(tag, 0, state, payload.length, tag.length);
        return base64(state);
    }

    private boolean verifyState(String merchantId, String state) {
        if (!configured()
                || !bindingValid(merchantId, appId, productId)
                || state == null
                || !TICKET.matcher(state).matches()) {
            return false;
        }
        byte[] raw = unbase64(state);
        if (raw == null || raw.length != 73 || raw[0] != 1) return false;
        byte[] payload = Arrays.copyOf(raw, 57);
        byte[] expected = Arrays.copyOf(hmac(stateKey, payload), 16);
        byte[] actual = Arrays.copyOfRange(raw, 57, 73);
        if (!MessageDigest.isEqual(expected, actual)) return false;
        ByteBuffer data = ByteBuffer.wrap(payload);
        data.get();
        long issued = data.getInt() & 0xffffffffL;
        long expires = data.getInt() & 0xffffffffL;
        data.position(17);
        byte[] deploymentField = new byte[8];
        data.get(deploymentField);
        if (!MessageDigest.isEqual(deploymentField, field(stateKey, "deployment", deployment.code()))) return false;
        byte[] entryField = new byte[8];
        data.get(entryField);
        if (!MessageDigest.isEqual(entryField, field(stateKey, "entry", "collect"))) return false;
        byte[] merchantField = new byte[8];
        data.get(merchantField);
        if (!MessageDigest.isEqual(merchantField, field(stateKey, "merchant", merchantId))) return false;
        byte[] productField = new byte[8];
        data.get(productField);
        if (!MessageDigest.isEqual(productField, field(stateKey, "product", productId))) return false;
        byte[] appField = new byte[8];
        data.get(appField);
        if (!MessageDigest.isEqual(appField, field(stateKey, "app", appId))) return false;
        long now = clock.instant().getEpochSecond();
        return expires - issued == STATE_TTL.toSeconds() && now <= expires && now >= issued - 5;
    }

    void validateState(String merchantId, String state) {
        if (!verifyState(merchantId, state)) throw new CommonException(UNSUPPORTED_CAPABILITY);
    }

    String exchange(String merchantId, String code, String state) {
        validateState(merchantId, state);
        if (!CODE.matcher(code == null ? "" : code).matches()) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        ensureExternalBudget();
        JsonNode reply;
        try {
            byte[] response = oauth.exchange(appId, secret, code, "authorization_code");
            if (response == null || response.length == 0 || response.length > 16384) {
                throw new CommonException(UNSUPPORTED_CAPABILITY);
            }
            reply = mapper.readTree(response);
        } catch (CommonException error) {
            throw error;
        } catch (RuntimeException failure) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        if (reply == null || (reply.has("errcode") && reply.path("errcode").asInt(0) != 0)) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        String openId = reply.path("openid").asString("");
        if (!OPEN_ID.matcher(openId).matches()) throw new CommonException(UNSUPPORTED_CAPABILITY);
        return issueTicket(merchantId, openId);
    }

    private void ensureExternalBudget() {
        var deadline = DeadlineContext.currentDeadlineNanos();
        if (deadline.isPresent()
                && DeadlineContext.remainingMillis(deadline.getAsLong()) < MIN_EXTERNAL_BUDGET_MILLIS) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
    }

    private String issueTicket(String merchantId, String openId) {
        if (!configured()
                || !bindingValid(merchantId, appId, productId)
                || !OPEN_ID.matcher(openId).matches()) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        long now = clock.instant().getEpochSecond();
        byte[] merchantBytes = merchantId.getBytes(StandardCharsets.UTF_8);
        byte[] openIdBytes = openId.getBytes(StandardCharsets.UTF_8);
        ByteBuffer plain = ByteBuffer.allocate(1 + 4 + 4 + 24 + 2 + merchantBytes.length + 1 + openIdBytes.length);
        plain.put((byte) 2);
        writeSeconds(plain, now);
        writeSeconds(plain, now + TICKET_TTL.toSeconds());
        plain.put(field(ticketKey, "deployment", deployment.code()));
        plain.putShort((short) merchantBytes.length);
        plain.put(merchantBytes);
        plain.put(field(ticketKey, "product", productId));
        plain.put(field(ticketKey, "app", appId));
        plain.put((byte) openIdBytes.length);
        plain.put(openIdBytes);
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(ticketKey, "AES"), new GCMParameterSpec(128, iv));
            byte[] ciphertext = cipher.doFinal(plain.array());
            byte[] ticket = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, ticket, 0, iv.length);
            System.arraycopy(ciphertext, 0, ticket, iv.length, ciphertext.length);
            return base64(ticket);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("Ticket encryption unavailable");
        }
    }

    private Resolved verifyTicket(String value) {
        if (!configured() || value == null || !TICKET.matcher(value).matches()) return null;
        byte[] raw = unbase64(value);
        if (raw == null || raw.length < 12 + 16 || raw.length > 768) return null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(ticketKey, "AES"),
                    new GCMParameterSpec(128, Arrays.copyOf(raw, 12)));
            byte[] plain = cipher.doFinal(Arrays.copyOfRange(raw, 12, raw.length));
            if (plain.length < 1 + 4 + 4 + 8 + 2 + 1 + 8 + 8 + 1 + 1 || plain[0] != 2) return null;
            ByteBuffer data = ByteBuffer.wrap(plain);
            data.get();
            long issued = data.getInt() & 0xffffffffL;
            long expires = data.getInt() & 0xffffffffL;
            byte[] deploymentField = new byte[8];
            data.get(deploymentField);
            if (!MessageDigest.isEqual(deploymentField, field(ticketKey, "deployment", deployment.code()))) return null;
            int merchantLength = data.getShort() & 0xffff;
            if (merchantLength < 1 || merchantLength > 256 || data.remaining() < merchantLength + 8 + 8 + 1 + 1) {
                return null;
            }
            byte[] merchantBytes = new byte[merchantLength];
            data.get(merchantBytes);
            byte[] productField = new byte[8];
            data.get(productField);
            if (!MessageDigest.isEqual(productField, field(ticketKey, "product", productId))) return null;
            byte[] appField = new byte[8];
            data.get(appField);
            if (!MessageDigest.isEqual(appField, field(ticketKey, "app", appId))) return null;
            int length = data.get() & 0xff;
            if (length < 1 || length > 128 || data.remaining() != length) return null;
            byte[] openIdBytes = new byte[length];
            data.get(openIdBytes);
            String merchantId = new String(merchantBytes, StandardCharsets.UTF_8);
            if (!Arrays.equals(merchantBytes, merchantId.getBytes(StandardCharsets.UTF_8))
                    || !bindingValid(merchantId, appId, productId)) {
                return null;
            }
            String openId = new String(openIdBytes, StandardCharsets.UTF_8);
            if (!OPEN_ID.matcher(openId).matches()) return null;
            long now = clock.instant().getEpochSecond();
            if (expires - issued != TICKET_TTL.toSeconds() || now > expires || now < issued - 5) return null;
            return new Resolved(
                    merchantId,
                    new ChannelIdentityInteractionDTO(PaymentBrand.WECHAT, openId, appId, PayerIdentityType.OPEN_ID));
        } catch (GeneralSecurityException | IllegalArgumentException invalid) {
            return null;
        }
    }

    boolean available(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders("X-Wechat-Ticket"));
        return values.size() == 1 && verifyTicket(values.getFirst()) != null;
    }

    Resolved resolve(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders("X-Wechat-Ticket"));
        if (values.size() != 1) throw new CommonException(UNSUPPORTED_CAPABILITY);
        Resolved resolved = verifyTicket(values.getFirst());
        if (resolved == null) throw new CommonException(UNSUPPORTED_CAPABILITY);
        return resolved;
    }
}
