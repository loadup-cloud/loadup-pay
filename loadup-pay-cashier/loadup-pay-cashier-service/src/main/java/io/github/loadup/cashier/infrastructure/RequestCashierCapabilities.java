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

import io.github.loadup.cashier.domain.WalletEnvironment;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class RequestCashierCapabilities {
    private final HttpServletRequest request;
    private final WechatCashierIdentity wechat;

    public RequestCashierCapabilities(HttpServletRequest request, WechatCashierIdentity wechat) {
        this.request = request;
        this.wechat = wechat;
    }

    public Set<PaymentChoiceDTO> choices() {
        String ua = request.getHeader("User-Agent");
        var supported = WalletEnvironment.supported(ua);
        if (supported.stream().anyMatch(choice -> choice.method() == PaymentMethod.JSAPI)
                && !wechat.available(request)) {
            return Set.of();
        }
        return supported;
    }
}
