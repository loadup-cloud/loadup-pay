/*
 * Copyright (C) 2025-2026 LoadUp Cloud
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
package io.github.loadup.productcenter.adapter.web;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.productcenter.client.command.CatalogActionCommand;
import io.github.loadup.productcenter.client.command.CatalogSaveCommand;
import io.github.loadup.productcenter.client.command.ContractActivateCommand;
import io.github.loadup.productcenter.client.command.ContractAppendCommand;
import io.github.loadup.productcenter.client.command.ContractSignCommand;
import io.github.loadup.productcenter.client.command.ContractStatusCommand;
import io.github.loadup.productcenter.client.dto.CatalogVersionDTO;
import io.github.loadup.productcenter.client.dto.ContractDecisionDTO;
import io.github.loadup.productcenter.client.dto.MerchantContractDTO;
import io.github.loadup.productcenter.client.facade.CatalogFacade;
import io.github.loadup.productcenter.client.facade.ContractResolveFacade;
import io.github.loadup.productcenter.client.facade.MerchantContractFacade;
import io.github.loadup.productcenter.client.query.CatalogPageQuery;
import io.github.loadup.productcenter.client.query.ContractHistoryQuery;
import io.github.loadup.productcenter.client.query.ContractResolveQuery;
import io.github.loadup.productcenter.client.query.MerchantContractPageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Product catalog, sales plan and merchant contract management endpoints. */
@RestController
@InternalApi
@RequestMapping("/api/internal/v1/productcenter/management")
@Tag(name = "Contract", description = "Product catalog, sales plans and merchant contracts")
public class ContractController {
    private static final String ADMIN_SERVICE =
            " and authentication.credentials.getClaimAsString('principal_type') == 'SERVICE'"
                    + " and authentication.credentials.getClaimAsString('service_id') == 'admin'"
                    + " and authentication.credentials.subject == 'admin'";

    private final CatalogFacade catalog;
    private final MerchantContractFacade contracts;
    private final ContractResolveFacade runtime;

    public ContractController(CatalogFacade catalog, MerchantContractFacade contracts, ContractResolveFacade runtime) {
        this.catalog = catalog;
        this.contracts = contracts;
        this.runtime = runtime;
    }

    @PostMapping("/catalog/save")
    @PreAuthorize("hasAuthority('pay:admin:contract:catalog:write')" + ADMIN_SERVICE)
    @Operation(summary = "Create or update a validated draft version")
    public ServiceResult<CatalogVersionDTO> save(@Valid @RequestBody CatalogSaveCommand command, Authentication actor) {
        return ServiceResult.success(catalog.save(command, actor.getName()));
    }

    @PostMapping("/catalog/page")
    @PreAuthorize("hasAuthority('pay:admin:contract:catalog:read')" + ADMIN_SERVICE)
    @Operation(summary = "Page catalog versions")
    public ServiceResult<PageDTO<CatalogVersionDTO>> catalogPage(@Valid @RequestBody CatalogPageQuery query) {
        return ServiceResult.success(catalog.page(query));
    }

    @PostMapping("/catalog/detail")
    @PreAuthorize("hasAuthority('pay:admin:contract:catalog:read')" + ADMIN_SERVICE)
    @Operation(summary = "Read a fixed catalog version")
    public ServiceResult<CatalogVersionDTO> catalogDetail(@Valid @RequestBody IdQuery query) {
        return ServiceResult.success(catalog.detail(query.id()));
    }

    @PostMapping("/catalog/publish")
    @PreAuthorize("hasAuthority('pay:admin:contract:catalog:publish')" + ADMIN_SERVICE)
    @Operation(summary = "Publish an immutable version after server validation")
    public ServiceResult<CatalogVersionDTO> publish(
            @Valid @RequestBody CatalogActionCommand command, Authentication actor) {
        return ServiceResult.success(catalog.publish(command, actor.getName()));
    }

    @PostMapping("/catalog/retire")
    @PreAuthorize("hasAuthority('pay:admin:contract:catalog:publish')" + ADMIN_SERVICE)
    @Operation(summary = "Retire a catalog version without rewriting signed contracts")
    public ServiceResult<CatalogVersionDTO> retire(
            @Valid @RequestBody CatalogActionCommand command, Authentication actor) {
        return ServiceResult.success(catalog.retire(command, actor.getName()));
    }

    @PostMapping("/merchant-contracts/preview")
    @PreAuthorize("hasAuthority('pay:admin:contract:merchant:sign')" + ADMIN_SERVICE)
    @Operation(summary = "Preview merchant terms using verified merchant facts")
    public ServiceResult<MerchantContractDTO> preview(
            @Valid @RequestBody ContractSignCommand command, Authentication actor) {
        return ServiceResult.success(contracts.preview(command, actor.getName()));
    }

    @PostMapping("/merchant-contracts/sign")
    @PreAuthorize("hasAuthority('pay:admin:contract:merchant:sign')" + ADMIN_SERVICE)
    @Operation(summary = "Sign a fixed sales plan with a durable idempotency key")
    public ServiceResult<MerchantContractDTO> sign(
            @Valid @RequestBody ContractSignCommand command, Authentication actor) {
        return ServiceResult.success(contracts.sign(command, actor.getName()));
    }

    @PostMapping("/merchant-contracts/page")
    @PreAuthorize("hasAuthority('pay:admin:contract:merchant:read')" + ADMIN_SERVICE)
    @Operation(summary = "Page signed merchant contracts")
    public ServiceResult<PageDTO<MerchantContractDTO>> contractPage(
            @Valid @RequestBody MerchantContractPageQuery query) {
        return ServiceResult.success(contracts.page(query));
    }

    @PostMapping("/merchant-contracts/detail")
    @PreAuthorize("hasAuthority('pay:admin:contract:merchant:read')" + ADMIN_SERVICE)
    @Operation(summary = "Read signed terms and their stored digest")
    public ServiceResult<MerchantContractDTO> contractDetail(@Valid @RequestBody IdQuery query) {
        return ServiceResult.success(contracts.detail(query.id()));
    }

    @PostMapping("/merchant-contracts/status")
    @PreAuthorize("hasAuthority('pay:admin:contract:merchant:manage')" + ADMIN_SERVICE)
    @Operation(summary = "Suspend, resume or terminate with generation checking")
    public ServiceResult<MerchantContractDTO> status(
            @Valid @RequestBody ContractStatusCommand command, Authentication actor) {
        return ServiceResult.success(contracts.changeStatus(command, actor.getName()));
    }

    @PostMapping("/runtime/resolve")
    @PreAuthorize("hasAuthority('pay:admin:contract:runtime:resolve')" + ADMIN_SERVICE)
    @Operation(summary = "Resolve signed capabilities; transaction facts must be validated by the caller")
    public ServiceResult<ContractDecisionDTO> resolve(@Valid @RequestBody ContractResolveQuery query) {
        return ServiceResult.success(runtime.resolve(query));
    }

    @PostMapping("/merchant-contracts/append")
    @PreAuthorize("hasAuthority('pay:admin:contract:merchant:sign')" + ADMIN_SERVICE)
    @Operation(summary = "Append merchant contract revisions")
    public ServiceResult<MerchantContractDTO> append(
            @Valid @RequestBody ContractAppendCommand request, Authentication actor) {
        return ServiceResult.success(contracts.append(request, actor.getName()));
    }

    @PostMapping("/merchant-contracts/activate")
    @PreAuthorize("hasAuthority('pay:admin:contract:merchant:manage')" + ADMIN_SERVICE)
    @Operation(summary = "Activate merchant contract revisions")
    public ServiceResult<MerchantContractDTO> activate(
            @Valid @RequestBody ContractActivateCommand request, Authentication actor) {
        return ServiceResult.success(contracts.activate(request, actor.getName()));
    }

    @PostMapping("/merchant-contracts/history")
    @PreAuthorize("hasAuthority('pay:admin:contract:merchant:read')" + ADMIN_SERVICE)
    @Operation(summary = "History merchant contract revisions")
    public ServiceResult<PageDTO<MerchantContractDTO>> history(@Valid @RequestBody ContractHistoryQuery request) {
        return ServiceResult.success(contracts.history(request));
    }
}
