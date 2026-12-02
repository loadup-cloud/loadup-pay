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
package io.github.loadup.admin.web;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.PageResponse;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.productcenter.client.command.ContractSignCommand;
import io.github.loadup.productcenter.client.command.ContractStatusCommand;
import io.github.loadup.productcenter.client.dto.CatalogVersionDTO;
import io.github.loadup.productcenter.client.dto.MerchantContractDTO;
import io.github.loadup.productcenter.client.http.ProductManagementHttpService;
import io.github.loadup.productcenter.client.query.MerchantContractPageQuery;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/merchantmng" + "/product")
public class ProductManagementController {
    private final ProductManagementHttpService center;
    private final ManagementResponses responses;
    private final ManagementAuthorization authorization;

    public ProductManagementController(
            ProductManagementHttpService center, ManagementResponses responses, ManagementAuthorization authorization) {
        this.center = center;
        this.responses = responses;
        this.authorization = authorization;
    }

    @PostMapping("/catalog/detail")
    @PreAuthorize("hasAuthority('contract:catalog:read')")
    public SuccessResponse<CatalogVersionDTO> catalogDetail(@Valid @RequestBody IdQuery request) {
        return SuccessResponse.of(
                responses.required(() -> center.catalogDetail(authorization.bearer("productcenter"), request)));
    }

    @PostMapping("/merchant-contracts/preview")
    @PreAuthorize("hasAuthority('contract:merchant:sign')")
    public SuccessResponse<MerchantContractDTO> preview(@Valid @RequestBody ContractSignCommand request) {
        return SuccessResponse.of(
                responses.required(() -> center.preview(authorization.bearer("productcenter"), request)));
    }

    @PostMapping("/merchant-contracts/sign")
    @PreAuthorize("hasAuthority('contract:merchant:sign')")
    public SuccessResponse<MerchantContractDTO> sign(@Valid @RequestBody ContractSignCommand request) {
        return SuccessResponse.of(
                responses.required(() -> center.sign(authorization.bearer("productcenter"), request)));
    }

    @PostMapping("/merchant-contracts/page")
    @PreAuthorize("hasAuthority('contract:merchant:read')")
    public PageResponse<MerchantContractDTO> contractPage(@Valid @RequestBody MerchantContractPageQuery request) {
        return PageResponse.of(
                responses.required(() -> center.contractPage(authorization.bearer("productcenter"), request)
                        .asResponse()));
    }

    @PostMapping("/merchant-contracts/detail")
    @PreAuthorize("hasAuthority('contract:merchant:read')")
    public SuccessResponse<MerchantContractDTO> contractDetail(@Valid @RequestBody IdQuery request) {
        return SuccessResponse.of(
                responses.required(() -> center.contractDetail(authorization.bearer("productcenter"), request)));
    }

    @PostMapping("/merchant-contracts/status")
    @PreAuthorize("hasAuthority('contract:merchant:manage')")
    public SuccessResponse<MerchantContractDTO> status(@Valid @RequestBody ContractStatusCommand request) {
        return SuccessResponse.of(
                responses.required(() -> center.status(authorization.bearer("productcenter"), request)));
    }
}
