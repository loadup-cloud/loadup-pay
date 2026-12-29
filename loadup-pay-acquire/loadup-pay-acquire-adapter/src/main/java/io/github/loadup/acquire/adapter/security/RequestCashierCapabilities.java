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
package io.github.loadup.acquire.adapter.security;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.acquire.app.port.CashierCapabilities;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Component
@Primary
public class RequestCashierCapabilities implements CashierCapabilities {
    private static final int MAX_HEADER_LENGTH = 128;

    private final HttpServletRequest request;

    public RequestCashierCapabilities(HttpServletRequest request) {
        this.request = request;
    }

    @Override
    public Set<PaymentChoiceDTO> choices() {
        var values = Collections.list(request.getHeaders("X-Checkout-Options"));
        if (values.isEmpty()) return Set.of();
        if (values.size() != 1) throw new CommonException(UNSUPPORTED_CAPABILITY);
        String header = values.getFirst();
        if (header == null || header.isBlank() || header.length() > MAX_HEADER_LENGTH) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        if (header.equals("NONE")) return Set.of();
        var choices = EnumSet.noneOf(Choice.class);
        for (String token : header.split(",", -1)) {
            if (token.isBlank() || !token.equals(token.trim())) {
                throw new CommonException(UNSUPPORTED_CAPABILITY);
            }
            Choice parsed = switch (token) {
                case "WECHAT.JSAPI" -> Choice.WECHAT_JSAPI;
                case "WECHAT.H5" -> Choice.WECHAT_H5;
                case "UNIONPAY.H5" -> Choice.UNION_H5;
                case "UNIONPAY.QR_CODE" -> Choice.UNION_QR;
                case "ALIPAY.H5" -> Choice.ALIPAY_H5;
                default -> throw new CommonException(UNSUPPORTED_CAPABILITY);
            };
            if (!choices.add(parsed)) throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        return choices.stream().map(Choice::value).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private enum Choice {
        UNION_H5(new PaymentChoiceDTO(PaymentBrand.UNIONPAY, PaymentMethod.H5)),
        UNION_QR(new PaymentChoiceDTO(PaymentBrand.UNIONPAY, PaymentMethod.QR_CODE)),
        ALIPAY_H5(new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5)),
        WECHAT_H5(new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5)),
        WECHAT_JSAPI(new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.JSAPI));

        private final PaymentChoiceDTO value;

        Choice(PaymentChoiceDTO value) {
            this.value = value;
        }

        PaymentChoiceDTO value() {
            return value;
        }
    }
}
