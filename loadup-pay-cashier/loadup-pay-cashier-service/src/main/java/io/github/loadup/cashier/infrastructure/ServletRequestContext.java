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

import io.github.loadup.cashier.app.RequestContext;
import io.github.loadup.cashier.client.error.CashierResultCodeEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class ServletRequestContext implements RequestContext {
    private final HttpServletRequest request;
    private final RequestCashierCapabilities options;
    private final WechatCashierIdentity wechat;

    public ServletRequestContext(
            HttpServletRequest request, RequestCashierCapabilities options, WechatCashierIdentity wechat) {
        this.request = request;
        this.options = options;
        this.wechat = wechat;
    }

    @Override
    public Set<PaymentChoiceDTO> options() {
        return options.choices();
    }

    @Override
    public Map<String, String> headers() {
        var authorization = Collections.list(request.getHeaders("Authorization"));
        var origin = Collections.list(request.getHeaders("Origin"));
        if (authorization.size() != 1
                || !authorization.getFirst().matches("Bearer [!-~]{1,121}")
                || origin.size() > 1
                || (!origin.isEmpty() && origin.getFirst().length() > 512)) {
            throw new CommonException(CashierResultCodeEnum.SESSION_UNAUTHORIZED);
        }
        var result = new HashMap<String, String>();
        result.put("X-Checkout-Authorization", authorization.getFirst());
        if (!origin.isEmpty()) result.put("X-Checkout-Origin", origin.getFirst());
        var allowed = options.choices().stream()
                .map(o -> o.channel().name() + "." + o.method().name())
                .sorted()
                .collect(Collectors.joining(","));
        result.put("X-Checkout-Options", allowed.isBlank() ? "NONE" : allowed);
        return result;
    }

    @Override
    public void attachPayer(Map<String, String> headers, PaymentChoiceDTO choice) {
        if (choice.method() == PaymentMethod.JSAPI) {
            var identity = wechat.resolve(request);
            headers.put("X-Checkout-Payer", identity.interaction().identifier());
            headers.put("X-Checkout-App", identity.interaction().appScope());
            headers.put("X-Checkout-Merchant", identity.merchantId());
        } else {
            headers.put("X-Checkout-IP", request.getRemoteAddr());
        }
    }
}
