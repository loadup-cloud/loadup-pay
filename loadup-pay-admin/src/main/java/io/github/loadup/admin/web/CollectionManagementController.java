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
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Assignment;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Entry;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Save;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Scope;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Settings;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Store;
import io.github.loadup.merchantcenter.client.http.MerchantManagementHttpService;
import io.github.loadup.payment.client.command.ChannelBindingPublishCommand;
import io.github.loadup.payment.client.command.ChannelBindingRevokeCommand;
import io.github.loadup.payment.client.command.ChannelBindingSuspendCommand;
import io.github.loadup.payment.client.command.RoutingProfilePublishCommand;
import io.github.loadup.payment.client.dto.ChannelBindingChangeDTO;
import io.github.loadup.payment.client.dto.ChannelBindingDTO;
import io.github.loadup.payment.client.dto.RoutingProfileDTO;
import io.github.loadup.payment.client.dto.RoutingProfileSpecDTO;
import io.github.loadup.payment.client.dto.RoutingRuleDTO;
import io.github.loadup.payment.client.http.RoutingManagementHttpService;
import io.github.loadup.payment.client.query.MerchantRoutingQuery;
import io.github.loadup.payment.client.query.RoutingProfileDetailQuery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/merchantmng/collections")
public class CollectionManagementController {
    private final MerchantManagementHttpService center;
    private final RoutingManagementHttpService routes;
    private final ManagementResponses responses;

    public CollectionManagementController(
            MerchantManagementHttpService center, RoutingManagementHttpService routes, ManagementResponses responses) {
        this.center = center;
        this.routes = routes;
        this.responses = responses;
    }

    @PostMapping("/stores")
    @PreAuthorize("hasAuthority('merchant:read')")
    public SuccessResponse<List<Store>> stores(@Valid @RequestBody IdQuery merchant) {
        return SuccessResponse.of(responses.required(() -> center.stores(merchant)));
    }

    @PostMapping("/settings")
    @PreAuthorize("hasAuthority('merchant:read')")
    public SuccessResponse<Settings> settings(@Valid @RequestBody Scope scope) {
        return SuccessResponse.of(responses.required(() -> center.settings(scope)));
    }

    @PostMapping("/store")
    @PreAuthorize("hasAuthority('merchant:write')")
    public SuccessResponse<Store> store(@Valid @RequestBody Store store) {
        return SuccessResponse.of(responses.required(() -> center.saveStore(store)));
    }

    @PostMapping("/assign")
    @PreAuthorize("hasAuthority('merchant:write')")
    public SuccessResponse<Entry> assign(@Valid @RequestBody Assignment assignment) {
        List<String> allowed = List.of();
        if ("PROFILE".equals(assignment.mode()) && assignment.profileRef() != null) {
            var merchant = assignment.scope().merchantId();
            var spec = responses
                    .required(() -> routes.detail(new RoutingProfileDetailQuery(merchant, assignment.profileRef())))
                    .spec();
            if (!merchant.equals(spec.payeeMerchantId())
                    || !assignment.profileRef().equals(spec.profileRef())) {
                throw new IllegalStateException("Routing profile mismatch");
            }
            allowed = spec.rules().stream()
                    .map(rule -> rule.channel().name() + "/" + rule.accessMode().name() + "/"
                            + rule.method().name())
                    .distinct()
                    .toList();
        }
        var save = new Save(assignment, allowed);
        return SuccessResponse.of(responses.required(() -> center.assign(save)));
    }

    @PostMapping("/rules")
    @PreAuthorize("hasAuthority('merchant:read')")
    public SuccessResponse<List<RoutingRuleDTO>> rules(@Valid @RequestBody RoutingProfileDetailQuery query) {
        return SuccessResponse.of(
                responses.required(() -> routes.detail(query)).spec().rules());
    }

    public record PublishProfile(
            @NotBlank @Size(max = 64) String payeeMerchantId,
            @NotBlank @Size(max = 64) String name,
            @NotBlank @Pattern(regexp = "[0-9a-f]{32}") String requestKey,
            @NotEmpty @Size(max = 100) List<@NotNull @Valid RoutingRuleDTO> rules) {}

    @PostMapping("/accounts")
    @PreAuthorize("hasAuthority('merchant:read')")
    public SuccessResponse<List<ChannelBindingDTO>> accounts(@Valid @RequestBody MerchantRoutingQuery command) {
        return SuccessResponse.of(responses.required(() -> routes.accounts(command)));
    }

    @PostMapping("/references")
    @PreAuthorize("hasAuthority('merchant:read')")
    public SuccessResponse<List<String>> references(@Valid @RequestBody MerchantRoutingQuery command) {
        return SuccessResponse.of(responses.required(() -> routes.references(command)));
    }

    @PostMapping("/publishAccount")
    @PreAuthorize("hasAuthority('merchant:binding:manage')")
    public SuccessResponse<ChannelBindingChangeDTO> publishAccount(
            @Valid @RequestBody ChannelBindingPublishCommand command) {
        responses.required(() -> center.detail(new IdQuery(command.payeeMerchantId())));
        return SuccessResponse.of(responses.required(() -> routes.publishAccount(command)));
    }

    @PostMapping("/suspendAccount")
    @PreAuthorize("hasAuthority('merchant:binding:manage')")
    public SuccessResponse<ChannelBindingChangeDTO> suspendAccount(
            @Valid @RequestBody ChannelBindingSuspendCommand command) {
        return SuccessResponse.of(responses.required(() -> routes.suspendAccount(command)));
    }

    @PostMapping("/revokeAccount")
    @PreAuthorize("hasAuthority('merchant:binding:manage')")
    public SuccessResponse<ChannelBindingChangeDTO> revokeAccount(
            @Valid @RequestBody ChannelBindingRevokeCommand command) {
        return SuccessResponse.of(responses.required(() -> routes.revokeAccount(command)));
    }

    @PostMapping("/publishProfile")
    @PreAuthorize("hasAuthority('merchant:routing:publish')")
    public SuccessResponse<RoutingProfileDTO> publishProfile(@Valid @RequestBody PublishProfile command) {
        responses.required(() -> center.detail(new IdQuery(command.payeeMerchantId())));
        String ref = command.name().strip() + " · " + command.requestKey();
        var spec = new RoutingProfileSpecDTO(ref, command.payeeMerchantId(), command.rules());
        var publish = new RoutingProfilePublishCommand(spec, command.requestKey());
        return SuccessResponse.of(responses.required(() -> routes.publishProfile(publish)));
    }
}
