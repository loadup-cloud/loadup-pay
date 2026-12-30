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
package io.github.loadup.acquire.adapter.web;

import io.github.loadup.acquire.client.command.CheckoutCreateCommand;
import io.github.loadup.acquire.client.command.StaticCheckoutCommand;
import io.github.loadup.acquire.client.dto.CheckoutDTO;
import io.github.loadup.acquire.client.error.AcquireResultCodeEnum;
import io.github.loadup.acquire.client.facade.CheckoutOrderFacade;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.components.webmvc.InternalApi;
import jakarta.validation.Valid;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@InternalApi
public class StaticCheckoutController {
    private final CheckoutOrderFacade orders;
    private final String productId;

    public StaticCheckoutController(CheckoutOrderFacade orders, @Value("${STATIC_QR_PRODUCT_ID:}") String productId) {
        this.orders = orders;
        this.productId = productId;
    }

    @PostMapping("/api/internal/v1/acquire/checkout/static/create")
    @PreAuthorize("hasAuthority('pay:acquire:static') and authentication.credentials.subject == 'cashier-static'"
            + " and authentication.credentials.getClaimAsString('principal_type') == 'MERCHANT_APP'")
    public ServiceResult<CheckoutDTO> create(@Valid @RequestBody StaticCheckoutCommand command) {
        if (!productId.equals(command.productId())) {
            throw new CommonException(AcquireResultCodeEnum.ACTION_FORBIDDEN);
        }
        String number = "QR"
                + DigestUtils.sha256(command.merchantId() + ":" + Objects.toString(command.storeId(), "") + ":"
                                + command.nonce())
                        .substring(0, 48);
        return ServiceResult.success(orders.staticCheckout(new CheckoutCreateCommand(
                command.merchantId(),
                number,
                productId,
                command.amountMinor(),
                "CNY",
                "商户收款",
                null,
                null,
                command.storeId())));
    }
}
