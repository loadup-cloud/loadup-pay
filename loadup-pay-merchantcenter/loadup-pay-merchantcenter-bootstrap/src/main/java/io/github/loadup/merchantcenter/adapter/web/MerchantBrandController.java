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
package io.github.loadup.merchantcenter.adapter.web;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.merchantcenter.client.dto.MerchantBrandDTO;
import io.github.loadup.merchantcenter.client.error.MerchantResultCodeEnum;
import io.github.loadup.merchantcenter.client.facade.MerchantFacade;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@InternalApi
public class MerchantBrandController {
    private final MerchantFacade merchants;

    public MerchantBrandController(MerchantFacade merchants) {
        this.merchants = merchants;
    }

    @PostMapping("/api/internal/v1/merchantcenter/brands/detail")
    @PreAuthorize("hasAuthority('pay:merchant:brand:read') and authentication.credentials.subject == 'cashier'"
            + " and authentication.credentials.getClaimAsString('principal_type') == 'SERVICE'")
    public ServiceResult<MerchantBrandDTO> detail(@Valid @RequestBody IdQuery query) {
        var merchant = merchants.detail(query.id());
        if (!"ACTIVE".equals(merchant.status())) {
            throw new CommonException(MerchantResultCodeEnum.NOT_FOUND);
        }
        var name = merchant.shortName();
        return ServiceResult.success(
                new MerchantBrandDTO(name == null || name.isBlank() ? merchant.name() : name, merchant.logoUrl()));
    }
}
