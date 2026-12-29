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
package io.github.loadup.merchantcenter.contract.infrastructure.client;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.components.serviceauth.ServiceAccessTokens;
import io.github.loadup.productcenter.app.support.ContractCodec;
import io.github.loadup.productcenter.client.error.ContractResultCodeEnum;
import io.github.loadup.productcenter.client.http.PlanHttpService;
import io.github.loadup.productcenter.domain.gateway.PlanSource;
import io.github.loadup.productcenter.domain.model.SalesPlanVersion;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class PlanHttpConfiguration {
    @Bean
    public PlanSource planSource(HttpTemplate http, ServiceAccessTokens tokens, ContractCodec codec) {
        var client = http.authenticatedServiceClient(
                "productcenter", PlanHttpService.class, () -> tokens.token("merchantcenter", "productcenter"));
        return id -> {
            var data = ServiceInvoker.invoke(
                    () -> client.fetch(new IdQuery(id)),
                    RemoteErrorMapper.none(),
                    ContractResultCodeEnum.MERCHANT_PROVIDER_UNAVAILABLE);
            if (!id.equals(data.id())
                    || data.expiresAt() == null
                    || !codec.digest(Map.of("id", id, "productId", data.productId(), "payload", data.payload()))
                            .equals(data.digest())) {
                throw new CommonException(ContractResultCodeEnum.INVALID_CATALOG_REFERENCE);
            }
            return new PlanSource.FrozenPlan(
                    id, data.productId(), codec.read(data.payload(), SalesPlanVersion.class), data.expiresAt());
        };
    }
}
