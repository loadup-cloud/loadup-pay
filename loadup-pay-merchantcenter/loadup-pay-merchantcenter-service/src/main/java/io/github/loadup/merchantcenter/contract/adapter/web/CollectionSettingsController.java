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

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.merchantcenter.client.contract.facade.MerchantContractFacade;
import io.github.loadup.merchantcenter.client.contract.query.CheckoutPreviewQuery;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Entry;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Save;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Scope;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Settings;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Store;
import io.github.loadup.merchantcenter.contract.app.port.CollectionGateway;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@InternalApi
@RequestMapping("/api/internal/v1/merchantcenter/management/collections")
public class CollectionSettingsController {
    private static final String ADMIN =
            " and authentication.credentials.getClaimAsString('principal_type') == 'SERVICE'"
                    + " and authentication.credentials.getClaimAsString('service_id') == 'admin'"
                    + " and authentication.credentials.subject == 'admin'";
    private final CollectionGateway gateway;

    private final MerchantContractFacade contracts;
    private final String staticProduct;

    public CollectionSettingsController(
            CollectionGateway gateway,
            MerchantContractFacade contracts,
            @Value("${STATIC_QR_PRODUCT_ID:}") String staticProduct) {
        this.contracts = contracts;
        this.staticProduct = staticProduct;
        this.gateway = gateway;
    }

    @PostMapping("/stores")
    @PreAuthorize("hasAuthority('pay:admin:merchant:read')" + ADMIN)
    public ServiceResult<List<Store>> stores(@Valid @RequestBody IdQuery merchant) {
        return ServiceResult.success(gateway.stores(merchant.id()));
    }

    @PostMapping("/settings")
    @PreAuthorize("hasAuthority('pay:admin:merchant:read')" + ADMIN)
    public ServiceResult<Settings> settings(@Valid @RequestBody Scope scope) {
        return ServiceResult.success(gateway.settings(scope));
    }

    @PostMapping("/store")
    @PreAuthorize("hasAuthority('pay:admin:merchant:write')" + ADMIN)
    public ServiceResult<Store> store(@Valid @RequestBody Store store) {
        return ServiceResult.success(gateway.save(store));
    }

    @PostMapping("/assign")
    @PreAuthorize("hasAuthority('pay:admin:merchant:write')" + ADMIN)
    public ServiceResult<Entry> assign(@Valid @RequestBody Save save) {
        return ServiceResult.success(gateway.assign(save));
    }

    @PostMapping("/code")
    @PreAuthorize("hasAuthority('pay:admin:merchant:read')" + ADMIN)
    public ServiceResult<String> code(@Valid @RequestBody IdQuery query) {
        String code = gateway.code(query.id());
        contracts.checkoutPreview(new CheckoutPreviewQuery(code, staticProduct));
        return ServiceResult.success(code);
    }
}
