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
import static io.github.loadup.cashier.client.error.CashierResultCodeEnum.NOT_FOUND;
import static io.github.loadup.cashier.client.error.CashierResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.acquire.client.command.StaticCheckoutCommand;
import io.github.loadup.acquire.client.dto.CheckoutDTO;
import io.github.loadup.cashier.client.CollectionFacade;
import io.github.loadup.cashier.client.error.CashierResultCodeEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.serviceauth.ServiceAccessTokens;
import io.github.loadup.merchantcenter.client.contract.dto.CheckoutPreviewDTO;
import io.github.loadup.merchantcenter.client.contract.query.CheckoutPreviewQuery;
import io.github.loadup.merchantcenter.client.dto.CollectionTargetDTO;
import io.github.loadup.merchantcenter.client.dto.MerchantBrandDTO;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.PostExchange;
import tools.jackson.databind.JsonNode;

@Service
public class CollectionCheckout implements CollectionFacade {
    public interface OAuth {
        @PostExchange(value = "/oauth2/token", contentType = "application/x-www-form-urlencoded")
        JsonNode issue(@RequestHeader("Authorization") String authorization, @RequestBody String form);
    }

    public interface Acquire {
        @PostExchange("/api/internal/v1/acquire/checkout/static/create")
        ServiceResult<CheckoutDTO> checkout(
                @RequestHeader("Authorization") String authorization, @RequestBody StaticCheckoutCommand order);
    }

    public interface Brands {
        @PostExchange("/api/internal/v1/merchantcenter/brands/detail")
        ServiceResult<MerchantBrandDTO> detail(@RequestBody IdQuery query);
    }

    public interface Contracts {
        @PostExchange("/api/internal/v1/merchantcenter/checkout/target")
        ServiceResult<CollectionTargetDTO> target(@RequestBody CheckoutPreviewQuery query);

        @PostExchange("/api/internal/v1/merchantcenter/checkout/preview")
        ServiceResult<CheckoutPreviewDTO> preview(@RequestBody CheckoutPreviewQuery query);
    }

    private static final Duration BUDGET = Duration.ofSeconds(12);
    private static final Set<String> THEMES = Set.of("DEFAULT", "COMPACT");

    private final HttpTemplate http;
    private final OAuth oauth;
    private final Acquire acquire;
    private final Brands brands;
    private final Contracts contracts;
    private final WechatCashierIdentity wechat;
    private final String publicOrigin;
    private final String productId;
    private final String secret;

    public CollectionCheckout(
            HttpTemplate http,
            ServiceAccessTokens tokens,
            WechatCashierIdentity wechat,
            @Value("${CASHIER_PUBLIC_ORIGIN:}") String publicOrigin,
            @Value("${STATIC_QR_PRODUCT_ID:}") String productId,
            @Value("${CASHIER_STATIC_CLIENT_SECRET:}") String secret) {
        this.publicOrigin = publicOrigin;
        this.productId = productId == null ? "" : productId.trim();
        this.secret = secret == null ? "" : secret;
        this.wechat = wechat;
        this.http = http;
        oauth = http.serviceClient("oauth2-server", OAuth.class);
        acquire = http.serviceClient("acquire", Acquire.class);
        brands = http.authenticatedServiceClient(
                "merchantcenter", Brands.class, () -> tokens.token("cashier", "merchantcenter"));
        contracts = http.authenticatedServiceClient(
                "merchantcenter", Contracts.class, () -> tokens.token("cashier", "merchantcenter"));
    }

    @Override
    public Profile profile(String id) {
        return http.withDeadline(BUDGET, () -> {
            var policy = publicData(contracts.preview(new CheckoutPreviewQuery(id, productId)));
            if (!THEMES.contains(policy.themeCode())) throw new CommonException(NOT_FOUND);
            var merchant = publicData(brands.detail(new IdQuery(policy.merchantId())));
            String authorizeUrl = null;
            if (policy.wechatJsapi() && wechat.configured()) {
                try {
                    authorizeUrl = wechat.authorizeUrl(id);
                } catch (CommonException unavailable) {
                    authorizeUrl = null;
                }
            }
            String name = policy.storeName() == null ? merchant.name() : merchant.name() + " · " + policy.storeName();
            return new Profile(name, merchant.logoUrl(), authorizeUrl, policy.themeCode());
        });
    }

    @Override
    public String checkout(String id, long amount, String nonce, WechatAuthorization authorization) {
        if (!staticClientConfigured()) throw new CommonException(DEPENDENCY_UNAVAILABLE);
        boolean authenticated = authorization != null;
        if (authenticated) {
            if (authorization.code() == null || authorization.state() == null) {
                throw new CommonException(UNSUPPORTED_CAPABILITY);
            }
            wechat.validateState(id, authorization.state());
        }
        return http.withDeadline(BUDGET, () -> {
            var target = publicData(contracts.target(new CheckoutPreviewQuery(id, productId)));
            String basic = HttpHeaders.encodeBasicAuth(
                    "cashier-static",
                    java.net.URLEncoder.encode(secret, StandardCharsets.UTF_8),
                    StandardCharsets.UTF_8);
            JsonNode token;
            try {
                token = oauth.issue(
                        "Basic " + basic,
                        "grant_type=client_credentials&scope=pay%3Aacquire%3Astatic+pay%3Aproduct%3Aadmit");
            } catch (RuntimeException failure) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
            String bearer = token == null ? "" : token.path("access_token").asString("");
            String tokenType = token == null ? "" : token.path("token_type").asString("");
            if (!"Bearer".equalsIgnoreCase(tokenType) || !bearer.matches("[!-~]{1,8192}")) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
            String ticket = authenticated
                    ? wechat.exchange(id, authorization.code(), authorization.state(), target.merchantId())
                    : null;
            var result = acquire.checkout(
                    "Bearer " + bearer,
                    new StaticCheckoutCommand(target.merchantId(), productId, amount, nonce, target.storeId()));
            var checkout = data(result);
            String url = checkout.checkoutUrl();
            if (url == null || url.isBlank() || url.contains("wxTicket=")) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
            validateCheckoutUrl(url);
            return appendTicket(url, ticket);
        });
    }

    private boolean staticClientConfigured() {
        return !productId.isBlank() && !secret.isBlank();
    }

    private void validateCheckoutUrl(String value) {
        try {
            URI uri = URI.create(value);
            if (!"https".equals(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getHost().isBlank()
                    || !("https://" + uri.getRawAuthority()).equals(publicOrigin)
                    || !"/checkout".equals(uri.getRawPath())
                    || uri.getRawQuery() != null
                    || uri.getRawUserInfo() != null
                    || uri.getRawFragment() == null
                    || uri.getRawFragment().isBlank()) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
        } catch (IllegalArgumentException invalid) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
    }

    private static String appendTicket(String url, String ticket) {
        if (ticket == null) return url;
        int hash = url.indexOf('#');
        if (hash < 0) return url + "#wxTicket=" + ticket;
        String separator = url.endsWith("#") || url.endsWith("&") ? "" : "&";
        return url + separator + "wxTicket=" + ticket;
    }

    private static <T> T data(ServiceResult<T> result) {
        if (result == null || result.result() == null) throw new CommonException(DEPENDENCY_UNAVAILABLE);
        String code = result.result().getCode();
        if ("SUCCESS".equals(code)) {
            if (result.data() == null) throw new CommonException(DEPENDENCY_UNAVAILABLE);
            return result.data();
        }
        for (var known : CashierResultCodeEnum.values()) {
            if (known.getCode().equals(code)) throw new CommonException(known);
        }
        throw new CommonException(DEPENDENCY_UNAVAILABLE);
    }

    private static <T> T publicData(ServiceResult<T> result) {
        if (result == null
                || result.result() == null
                || !"SUCCESS".equals(result.result().getCode())
                || result.data() == null) {
            throw new CommonException(NOT_FOUND);
        }
        return result.data();
    }
}
