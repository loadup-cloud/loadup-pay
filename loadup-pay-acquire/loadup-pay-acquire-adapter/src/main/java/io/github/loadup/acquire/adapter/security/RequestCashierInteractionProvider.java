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
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.ChannelIdentityInteractionDTO;
import io.github.loadup.contracts.payment.H5SceneInteractionDTO;
import io.github.loadup.contracts.payment.H5SceneType;
import io.github.loadup.contracts.payment.NoInteractionDTO;
import io.github.loadup.contracts.payment.PayerClientIp;
import io.github.loadup.contracts.payment.PayerIdentityType;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentInteractionDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import org.springframework.stereotype.Component;

/** No caller-supplied payer identity or forwarding-header chain is accepted by the hosted API. */
@Component
public class RequestCashierInteractionProvider implements CashierInteractionProvider {
    private final HttpServletRequest request;

    private final RequestCashierCapabilities options;

    public RequestCashierInteractionProvider(HttpServletRequest request, RequestCashierCapabilities options) {
        this.options = options;
        this.request = request;
    }

    @Override
    public PaymentInteractionDTO prepare(CashierActor actor, String payeeMerchantId, PaymentChoiceDTO choice) {
        if (!options.choices().contains(choice)) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        if (choice.channel() == PaymentBrand.UNIONPAY) return new NoInteractionDTO();
        if (choice.method() == PaymentMethod.JSAPI) {
            String payer = singleHeader("X-Checkout-Payer", 128);
            String app = singleHeader("X-Checkout-App", 64);
            String merchant = singleHeader("X-Checkout-Merchant", 64);
            if (payer == null || app == null || merchant == null) {
                throw new CommonException(INVALID_ARGUMENT);
            }
            if (!merchant.equals(payeeMerchantId)) {
                throw new CommonException(UNSUPPORTED_CAPABILITY);
            }
            return new ChannelIdentityInteractionDTO(choice.channel(), payer, app, PayerIdentityType.OPEN_ID);
        }
        String payerIp = singleHeader("X-Checkout-IP", 45);
        if (!PayerClientIp.isValid(payerIp)) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return new H5SceneInteractionDTO(payerIp, H5SceneType.WAP);
    }

    private String singleHeader(String name, int maxLength) {
        var values = Collections.list(request.getHeaders(name));
        if (values.size() != 1) return null;
        String value = values.getFirst();
        if (value == null
                || value.isBlank()
                || value.length() > maxLength
                || value.chars().anyMatch(character -> character < 0x21 || character > 0x7e)) {
            return null;
        }
        return value;
    }
}
