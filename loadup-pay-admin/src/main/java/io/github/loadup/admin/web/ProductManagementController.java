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
import io.github.loadup.merchantcenter.client.contract.command.ContractActivateCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractAppendCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractSignCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractStatusCommand;
import io.github.loadup.merchantcenter.client.contract.dto.MerchantContractDTO;
import io.github.loadup.merchantcenter.client.contract.http.ContractManagementHttpService;
import io.github.loadup.merchantcenter.client.contract.query.ContractHistoryQuery;
import io.github.loadup.merchantcenter.client.contract.query.MerchantContractPageQuery;
import io.github.loadup.productcenter.client.dto.CatalogVersionDTO;
import io.github.loadup.productcenter.client.http.ProductManagementHttpService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Merchant product management endpoints. */
@RestController
@RequestMapping("/api/merchantmng" + "/product")
public class ProductManagementController {
    private final ProductManagementHttpService center;
    private final ContractManagementHttpService contracts;
    private final ManagementResponses responses;

    public ProductManagementController(
            ProductManagementHttpService center,
            ContractManagementHttpService contracts,
            ManagementResponses responses) {
        this.center = center;
        this.contracts = contracts;
        this.responses = responses;
    }

    @PostMapping("/catalog/detail")
    @PreAuthorize("hasAuthority('contract:catalog:read')")
    public SuccessResponse<CatalogVersionDTO> catalogDetail(@Valid @RequestBody IdQuery request) {
        return SuccessResponse.of(responses.required(() -> center.catalogDetail(request)));
    }

    @PostMapping("/merchant-contracts/preview")
    @PreAuthorize("hasAuthority('contract:merchant:sign')")
    public SuccessResponse<MerchantContractDTO> preview(@Valid @RequestBody ContractSignCommand request) {
        return SuccessResponse.of(responses.required(() -> contracts.preview(request)));
    }

    @PostMapping("/merchant-contracts/sign")
    @PreAuthorize("hasAuthority('contract:merchant:sign')")
    public SuccessResponse<MerchantContractDTO> sign(@Valid @RequestBody ContractSignCommand request) {
        return SuccessResponse.of(responses.required(() -> contracts.sign(request)));
    }

    @PostMapping("/merchant-contracts/page")
    @PreAuthorize("hasAuthority('contract:merchant:read')")
    public PageResponse<MerchantContractDTO> contractPage(@Valid @RequestBody MerchantContractPageQuery request) {
        return PageResponse.of(responses.required(() -> contracts.contractPage(request)));
    }

    @PostMapping("/merchant-contracts/detail")
    @PreAuthorize("hasAuthority('contract:merchant:read')")
    public SuccessResponse<MerchantContractDTO> contractDetail(@Valid @RequestBody IdQuery request) {
        return SuccessResponse.of(responses.required(() -> contracts.contractDetail(request)));
    }

    @PostMapping("/merchant-contracts/status")
    @PreAuthorize("hasAuthority('contract:merchant:manage')")
    public SuccessResponse<MerchantContractDTO> status(@Valid @RequestBody ContractStatusCommand request) {
        return SuccessResponse.of(responses.required(() -> contracts.status(request)));
    }

    @PostMapping("/merchant-contracts/append")
    @PreAuthorize("hasAuthority('contract:merchant:sign')")
    public SuccessResponse<MerchantContractDTO> append(@Valid @RequestBody ContractAppendCommand request) {
        return SuccessResponse.of(responses.required(() -> contracts.append(request)));
    }

    @PostMapping("/merchant-contracts/activate")
    @PreAuthorize("hasAuthority('contract:merchant:manage')")
    public SuccessResponse<MerchantContractDTO> activate(@Valid @RequestBody ContractActivateCommand request) {
        return SuccessResponse.of(responses.required(() -> contracts.activate(request)));
    }

    @PostMapping("/merchant-contracts/history")
    @PreAuthorize("hasAuthority('contract:merchant:read')")
    public PageResponse<MerchantContractDTO> history(@Valid @RequestBody ContractHistoryQuery request) {
        return PageResponse.of(responses.required(() -> contracts.history(request)));
    }
}
