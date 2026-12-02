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
package io.github.loadup.acquire.adapter.security;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.acquire.app.port.CashierInteractionProvider;
import io.github.loadup.acquire.app.security.CashierActor;
import io.github.loadup.acquire.client.dto.payment.H5SceneInteractionDTO;
import io.github.loadup.acquire.client.dto.payment.PaymentInteractionDTO;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.H5SceneType;
import io.github.loadup.contracts.payment.PayerClientIp;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/** No caller-supplied payer identity or forwarding-header chain is accepted by the hosted API. */
@Component
public class RequestCashierInteractionProvider implements CashierInteractionProvider {
    private final HttpServletRequest request;

    public RequestCashierInteractionProvider(HttpServletRequest request) {
        this.request = request;
    }

    @Override
    public PaymentInteractionDTO prepare(CashierActor actor, PaymentChoiceDTO choice) {
        if (choice.method() != PaymentMethod.H5) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        String payerIp = request.getRemoteAddr();
        if (!PayerClientIp.isValid(payerIp)) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return new H5SceneInteractionDTO(payerIp, H5SceneType.WAP);
    }
}
