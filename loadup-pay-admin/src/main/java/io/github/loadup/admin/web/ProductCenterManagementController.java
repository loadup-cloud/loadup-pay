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
import io.github.loadup.merchantcenter.client.contract.command.ContractStatusCommand;
import io.github.loadup.merchantcenter.client.contract.command.LimitPolicyPublishCommand;
import io.github.loadup.merchantcenter.client.contract.command.LimitPolicyReplayCommand;
import io.github.loadup.merchantcenter.client.contract.dto.LimitPolicyPublicationDTO;
import io.github.loadup.merchantcenter.client.contract.dto.MerchantContractDTO;
import io.github.loadup.merchantcenter.client.contract.http.ContractManagementHttpService;
import io.github.loadup.merchantcenter.client.contract.query.MerchantContractPageQuery;
import io.github.loadup.productcenter.client.command.CatalogActionCommand;
import io.github.loadup.productcenter.client.command.CatalogSaveCommand;
import io.github.loadup.productcenter.client.dto.CatalogVersionDTO;
import io.github.loadup.productcenter.client.http.ProductManagementHttpService;
import io.github.loadup.productcenter.client.query.CatalogPageQuery;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Product center management endpoints. */
@RestController
@RequestMapping("/api/productmng")
public class ProductCenterManagementController {
    private final ProductManagementHttpService center;
    private final ContractManagementHttpService contracts;
    private final ManagementResponses responses;

    public ProductCenterManagementController(
            ProductManagementHttpService center,
            ContractManagementHttpService contracts,
            ManagementResponses responses) {
        this.center = center;
        this.contracts = contracts;
        this.responses = responses;
    }

    @PostMapping("/catalog/save")
    @PreAuthorize("hasAuthority('contract:catalog:write')")
    public SuccessResponse<CatalogVersionDTO> save(@Valid @RequestBody CatalogSaveCommand request) {
        return SuccessResponse.of(responses.required(() -> center.save(request)));
    }

    @PostMapping("/catalog/page")
    @PreAuthorize("hasAuthority('contract:catalog:read')")
    public PageResponse<CatalogVersionDTO> catalogPage(@Valid @RequestBody CatalogPageQuery request) {
        return PageResponse.of(responses.required(() -> center.catalogPage(request)));
    }

    @PostMapping("/catalog/detail")
    @PreAuthorize("hasAuthority('contract:catalog:read')")
    public SuccessResponse<CatalogVersionDTO> catalogDetail(@Valid @RequestBody IdQuery request) {
        return SuccessResponse.of(responses.required(() -> center.catalogDetail(request)));
    }

    @PostMapping("/catalog/publish")
    @PreAuthorize("hasAuthority('contract:catalog:publish')")
    public SuccessResponse<CatalogVersionDTO> publish(@Valid @RequestBody CatalogActionCommand request) {
        return SuccessResponse.of(responses.required(() -> center.publish(request)));
    }

    @PostMapping("/catalog/retire")
    @PreAuthorize("hasAuthority('contract:catalog:publish')")
    public SuccessResponse<CatalogVersionDTO> retire(@Valid @RequestBody CatalogActionCommand request) {
        return SuccessResponse.of(responses.required(() -> center.retire(request)));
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

    @PostMapping("/limit-publications/publish")
    @PreAuthorize("hasAuthority('pay:product:publish')")
    public SuccessResponse<LimitPolicyPublicationDTO> publishLimits(
            @Valid @RequestBody LimitPolicyPublishCommand request) {
        return SuccessResponse.of(responses.required(() -> contracts.publishLimits(request)));
    }

    @PostMapping("/limit-publications/detail")
    @PreAuthorize("hasAuthority('pay:product:publication:read')")
    public SuccessResponse<LimitPolicyPublicationDTO> limitPublication(@Valid @RequestBody IdQuery request) {
        return SuccessResponse.of(responses.required(() -> contracts.limitPublication(request)));
    }

    @PostMapping("/limit-publications/replay")
    @PreAuthorize("hasAuthority('pay:product:publication:replay')")
    public SuccessResponse<LimitPolicyPublicationDTO> replayLimits(
            @Valid @RequestBody LimitPolicyReplayCommand request) {
        return SuccessResponse.of(responses.required(() -> contracts.replayLimits(request)));
    }
}
