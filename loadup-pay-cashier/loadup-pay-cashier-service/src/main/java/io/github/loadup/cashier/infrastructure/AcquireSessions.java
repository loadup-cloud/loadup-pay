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

import io.github.loadup.cashier.app.SessionGateway;
import io.github.loadup.cashier.client.command.CashierPaymentRecoverCommand;
import io.github.loadup.cashier.client.command.CashierPaymentStartCommand;
import io.github.loadup.cashier.client.dto.CashierOrderDTO;
import io.github.loadup.cashier.client.dto.CashierPaymentDTO;
import io.github.loadup.cashier.client.dto.CashierPaymentRecoveryDTO;
import io.github.loadup.cashier.client.error.CashierResultCodeEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.serviceauth.ServiceAccessTokens;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.PostExchange;

@Component
public class AcquireSessions implements SessionGateway {
    public interface Sessions {
        @PostExchange("/api/internal/v1/acquire/cashier/order/summary")
        ServiceResult<io.github.loadup.acquire.client.dto.CashierOrderDTO> summary(
                @RequestHeader Map<String, String> headers, @RequestBody IdQuery query);

        @PostExchange("/api/internal/v1/acquire/cashier/payments/start")
        ServiceResult<io.github.loadup.acquire.client.dto.CashierPaymentDTO> start(
                @RequestHeader Map<String, String> headers,
                @RequestBody io.github.loadup.acquire.client.command.CashierPaymentStartCommand command);

        @PostExchange("/api/internal/v1/acquire/cashier/payments/progress")
        ServiceResult<io.github.loadup.acquire.client.dto.CashierPaymentDTO> progress(
                @RequestHeader Map<String, String> headers, @RequestBody IdQuery query);

        @PostExchange("/api/internal/v1/acquire/cashier/payments/recover")
        ServiceResult<io.github.loadup.acquire.client.dto.CashierPaymentRecoveryDTO> recover(
                @RequestHeader Map<String, String> headers,
                @RequestBody io.github.loadup.acquire.client.command.CashierPaymentRecoverCommand command);
    }

    private final RemoteContractConverter converter;
    private final Sessions sessions;

    public AcquireSessions(HttpTemplate http, ServiceAccessTokens tokens, RemoteContractConverter converter) {
        this.converter = converter;
        sessions = http.authenticatedServiceClient("acquire", Sessions.class, () -> tokens.token("cashier", "acquire"));
    }

    private static <T> T unwrap(ServiceResult<T> result) {
        if (result == null || result.result() == null)
            throw new CommonException(CashierResultCodeEnum.DEPENDENCY_UNAVAILABLE);
        if ("SUCCESS".equals(result.result().getCode()) && result.data() != null) return result.data();
        for (var code : CashierResultCodeEnum.values()) {
            if (code.getCode().equals(result.result().getCode())) throw new CommonException(code);
        }
        throw new CommonException(CashierResultCodeEnum.DEPENDENCY_UNAVAILABLE);
    }

    @Override
    public CashierOrderDTO summary(Map<String, String> headers, IdQuery query) {
        return converter.order(unwrap(sessions.summary(headers, query)));
    }

    @Override
    public CashierPaymentDTO start(Map<String, String> headers, CashierPaymentStartCommand command) {
        return converter.payment(unwrap(sessions.start(headers, converter.command(command))));
    }

    @Override
    public CashierPaymentDTO progress(Map<String, String> headers, IdQuery query) {
        return converter.payment(unwrap(sessions.progress(headers, query)));
    }

    @Override
    public CashierPaymentRecoveryDTO recover(Map<String, String> headers, CashierPaymentRecoverCommand command) {
        return converter.recovery(unwrap(sessions.recover(headers, converter.command(command))));
    }
}
