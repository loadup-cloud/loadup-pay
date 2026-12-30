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
package io.github.loadup.merchantcenter.adapter.web;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.merchantcenter.client.command.MerchantActionGrantCommand;
import io.github.loadup.merchantcenter.client.command.MerchantActionGrantRevokeCommand;
import io.github.loadup.merchantcenter.client.command.MerchantRelationshipCreateCommand;
import io.github.loadup.merchantcenter.client.command.MerchantRelationshipRevokeCommand;
import io.github.loadup.merchantcenter.client.dto.MerchantActionGrantDTO;
import io.github.loadup.merchantcenter.client.dto.MerchantRelationshipDTO;
import io.github.loadup.merchantcenter.client.facade.MerchantAuthorizationFacade;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Merchant relationship and action-grant authorization endpoints. */
@RestController
@InternalApi
@RequestMapping("/api/internal/v1/merchantcenter/management")
@Tag(name = "Merchant authorization", description = "HTTP 200 responses use ServiceResult envelopes")
public class MerchantAuthorizationController {
    private final MerchantAuthorizationFacade authorization;

    public MerchantAuthorizationController(MerchantAuthorizationFacade authorization) {
        this.authorization = authorization;
    }

    @PostMapping("/relationships/create")
    @Operation(summary = "Create an explicit merchant management relationship")
    public ServiceResult<MerchantRelationshipDTO> create(
            @Valid @RequestBody MerchantRelationshipCreateCommand command) {
        return ServiceResult.success(authorization.createRelationship(command));
    }

    @PostMapping("/relationships/revoke")
    @Operation(summary = "Revoke a merchant management relationship")
    public ServiceResult<MerchantRelationshipDTO> revoke(
            @Valid @RequestBody MerchantRelationshipRevokeCommand command) {
        return ServiceResult.success(authorization.revokeRelationship(command));
    }

    @PostMapping("/grants/static-checkout")
    @Operation(summary = "Find the static cashier order creation grant for a merchant")
    public ServiceResult<List<MerchantActionGrantDTO>> staticCheckoutGrants(@Valid @RequestBody IdQuery merchant) {
        return ServiceResult.success(authorization.staticCheckoutGrants(merchant));
    }

    @PostMapping("/grants/create")
    @Operation(summary = "Grant one explicit action to a principal")
    public ServiceResult<MerchantActionGrantDTO> grant(@Valid @RequestBody MerchantActionGrantCommand command) {
        return ServiceResult.success(authorization.grant(command));
    }

    @PostMapping("/grants/revoke")
    @Operation(summary = "Revoke one action grant")
    public ServiceResult<MerchantActionGrantDTO> revokeGrant(
            @Valid @RequestBody MerchantActionGrantRevokeCommand command) {
        return ServiceResult.success(authorization.revokeGrant(command));
    }
}
