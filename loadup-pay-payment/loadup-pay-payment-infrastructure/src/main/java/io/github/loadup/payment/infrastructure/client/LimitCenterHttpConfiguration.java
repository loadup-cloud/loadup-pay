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

import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.serviceauth.ServiceAccessTokens;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.payment.infrastructure.config.PaymentLimitProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Configures the HTTP client used to reach the limit center. */
@Configuration(proxyBeanMethods = false)
public class LimitCenterHttpConfiguration {
    @Bean
    public LimitCenterHttpService limitCenterHttpService(
            HttpTemplate http, ServiceAccessTokens tokens, PaymentLimitProperties properties) {
        return http.authenticatedServiceClient(
                "limitcenter",
                LimitCenterHttpService.class,
                () -> tokens.token(properties.serviceId(), properties.audience()));
    }
}
