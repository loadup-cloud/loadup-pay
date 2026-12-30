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
package io.github.loadup.merchantcenter.contract.adapter.web;

import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.merchantcenter.client.contract.dto.CheckoutPreviewDTO;
import io.github.loadup.merchantcenter.client.contract.facade.MerchantContractFacade;
import io.github.loadup.merchantcenter.client.contract.query.CheckoutPreviewQuery;
import io.github.loadup.merchantcenter.client.dto.CollectionTargetDTO;
import io.github.loadup.merchantcenter.contract.app.port.CollectionGateway;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@InternalApi
public class CheckoutPreviewController {
    private final MerchantContractFacade contracts;

    private final CollectionGateway collections;

    public CheckoutPreviewController(MerchantContractFacade contracts, CollectionGateway collections) {
        this.collections = collections;
        this.contracts = contracts;
    }

    @PostMapping("/api/internal/v1/merchantcenter/checkout/preview")
    @PreAuthorize("hasAuthority('pay:product:checkout:preview') and authentication.credentials.subject == 'cashier'"
            + " and authentication.credentials.getClaimAsString('principal_type') == 'SERVICE'")
    public ServiceResult<CheckoutPreviewDTO> preview(@Valid @RequestBody CheckoutPreviewQuery query) {
        return ServiceResult.success(contracts.checkoutPreview(query));
    }

    @PostMapping("/api/internal/v1/merchantcenter/checkout/target")
    @PreAuthorize("hasAuthority('pay:product:checkout:preview') and authentication.credentials.subject == 'cashier'"
            + " and authentication.credentials.getClaimAsString('principal_type') == 'SERVICE'")
    public ServiceResult<CollectionTargetDTO> target(@Valid @RequestBody CheckoutPreviewQuery query) {
        var target = collections.target(query.codeId(), query.productId());
        return ServiceResult.success(new CollectionTargetDTO(target.merchantId(), target.storeId()));
    }
}
