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
package io.github.loadup.admin.config;

import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.serviceauth.ServiceAccessTokens;
import io.github.loadup.merchantcenter.client.contract.http.ContractManagementHttpService;
import io.github.loadup.merchantcenter.client.http.MerchantManagementHttpService;
import io.github.loadup.payment.client.http.PaymentRecoveryOperationsHttpService;
import io.github.loadup.payment.client.http.RoutingManagementHttpService;
import io.github.loadup.productcenter.client.http.ProductManagementHttpService;
import io.github.loadup.realtime.client.http.MerchantTradeQueryHttpService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Declares the management HTTP client beans. */
@Configuration(proxyBeanMethods = false)
public class ManagementHttpConfiguration {
    @Bean
    public OAuthClientManagementHttpService oauthClientManagementHttp(HttpTemplate http, ServiceAccessTokens tokens) {
        return http.authenticatedServiceClient(
                "oauth-management",
                OAuthClientManagementHttpService.class,
                () -> tokens.token("admin", "oauth2-server"));
    }

    @Bean
    public MerchantManagementHttpService merchantcenterManagementHttp(HttpTemplate http, ServiceAccessTokens tokens) {
        return http.authenticatedServiceClient(
                "merchantcenter", MerchantManagementHttpService.class, () -> tokens.token("admin", "merchantcenter"));
    }

    @Bean
    public PaymentRecoveryOperationsHttpService paymentRecoveryHttp(HttpTemplate http, ServiceAccessTokens tokens) {
        return http.authenticatedServiceClient(
                "payment", PaymentRecoveryOperationsHttpService.class, () -> tokens.token("admin", "payment"));
    }

    @Bean
    public ProductManagementHttpService productcenterManagementHttp(HttpTemplate http, ServiceAccessTokens tokens) {
        return http.authenticatedServiceClient(
                "productcenter", ProductManagementHttpService.class, () -> tokens.token("admin", "productcenter"));
    }

    @Bean
    public MerchantTradeQueryHttpService realtimeTradeQueryHttp(HttpTemplate http, ServiceAccessTokens tokens) {
        return http.authenticatedServiceClient(
                "realtime", MerchantTradeQueryHttpService.class, () -> tokens.token("admin", "realtime"));
    }

    @Bean
    public ContractManagementHttpService contractManagementHttp(HttpTemplate http, ServiceAccessTokens tokens) {
        return http.authenticatedServiceClient(
                "merchantcenter", ContractManagementHttpService.class, () -> tokens.token("admin", "merchantcenter"));
    }

    @Bean
    public RoutingManagementHttpService routingManagementHttp(HttpTemplate http, ServiceAccessTokens tokens) {
        return http.authenticatedServiceClient(
                "payment", RoutingManagementHttpService.class, () -> tokens.token("admin", "payment"));
    }

    @Bean
    public NotificationInboxHttpService notificationInboxHttp(HttpTemplate http) {
        return http.serviceClient("notificationcenter", NotificationInboxHttpService.class);
    }
}
