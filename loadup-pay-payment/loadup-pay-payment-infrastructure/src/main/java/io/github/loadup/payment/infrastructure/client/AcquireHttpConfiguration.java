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
package io.github.loadup.payment.infrastructure.client;

import io.github.loadup.acquire.client.http.AcquireHttpService;
import io.github.loadup.acquire.client.http.RefundExecutionOutcomeHttpService;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.serviceauth.ServiceAccessTokens;
import io.github.loadup.payment.infrastructure.config.PaymentAcquireProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Configures the HTTP client used to reach the acquire service. */
@Configuration(proxyBeanMethods = false)
public class AcquireHttpConfiguration {
    @Bean
    public AcquireHttpService acquireHttpService(
            HttpTemplate http, ServiceAccessTokens tokens, PaymentAcquireProperties properties) {
        return http.authenticatedServiceClient(
                "acquire", AcquireHttpService.class, () -> tokens.token(properties.serviceId(), properties.audience()));
    }

    @Bean
    public RefundExecutionOutcomeHttpService refundExecutionOutcomeHttpService(
            HttpTemplate http, ServiceAccessTokens tokens, PaymentAcquireProperties properties) {
        return http.authenticatedServiceClient(
                "acquire",
                RefundExecutionOutcomeHttpService.class,
                () -> tokens.token(properties.serviceId(), properties.audience()));
    }
}
