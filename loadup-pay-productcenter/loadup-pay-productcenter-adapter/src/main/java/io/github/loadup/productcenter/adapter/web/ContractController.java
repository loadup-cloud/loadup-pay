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
import io.github.loadup.productcenter.client.dto.CatalogVersionDTO;
import io.github.loadup.productcenter.client.facade.CatalogFacade;
import io.github.loadup.productcenter.client.query.CatalogPageQuery;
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

    public ContractController(CatalogFacade catalog) {
        this.catalog = catalog;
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
}
