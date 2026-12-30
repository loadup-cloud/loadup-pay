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
package io.github.loadup.payment.adapter.web;

import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.payment.client.command.ChannelBindingPublishCommand;
import io.github.loadup.payment.client.command.ChannelBindingRevokeCommand;
import io.github.loadup.payment.client.command.ChannelBindingSuspendCommand;
import io.github.loadup.payment.client.command.RoutingProfilePublishCommand;
import io.github.loadup.payment.client.dto.ChannelBindingChangeDTO;
import io.github.loadup.payment.client.dto.ChannelBindingDTO;
import io.github.loadup.payment.client.dto.RoutingProfileDTO;
import io.github.loadup.payment.client.facade.ChannelBindingFacade;
import io.github.loadup.payment.client.facade.RoutingProfileFacade;
import io.github.loadup.payment.client.http.RoutingManagementHttpService;
import io.github.loadup.payment.client.query.MerchantRoutingQuery;
import io.github.loadup.payment.client.query.RoutingProfileDetailQuery;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@InternalApi
public class RoutingManagementController {
    private final RoutingProfileFacade profiles;

    private final ChannelBindingFacade bindings;

    public RoutingManagementController(RoutingProfileFacade profiles, ChannelBindingFacade bindings) {
        this.bindings = bindings;
        this.profiles = profiles;
    }

    @PostMapping(RoutingManagementHttpService.PATH)
    public ServiceResult<RoutingProfileDTO> detail(@Valid @RequestBody RoutingProfileDetailQuery query) {
        return ServiceResult.success(profiles.detail(query));
    }

    @PostMapping("/api/internal/v1/payment/merchant-routing/accounts")
    public ServiceResult<List<ChannelBindingDTO>> accounts(@Valid @RequestBody MerchantRoutingQuery command) {
        return ServiceResult.success(bindings.accounts(command));
    }

    @PostMapping("/api/internal/v1/payment/merchant-routing/references")
    public ServiceResult<List<String>> references(@Valid @RequestBody MerchantRoutingQuery command) {
        return ServiceResult.success(profiles.references(command));
    }

    @PostMapping("/api/internal/v1/payment/merchant-routing/publishAccount")
    public ServiceResult<ChannelBindingChangeDTO> publishAccount(
            @Valid @RequestBody ChannelBindingPublishCommand command) {
        return ServiceResult.success(bindings.publish(command));
    }

    @PostMapping("/api/internal/v1/payment/merchant-routing/suspendAccount")
    public ServiceResult<ChannelBindingChangeDTO> suspendAccount(
            @Valid @RequestBody ChannelBindingSuspendCommand command) {
        return ServiceResult.success(bindings.suspend(command));
    }

    @PostMapping("/api/internal/v1/payment/merchant-routing/revokeAccount")
    public ServiceResult<ChannelBindingChangeDTO> revokeAccount(
            @Valid @RequestBody ChannelBindingRevokeCommand command) {
        return ServiceResult.success(bindings.revoke(command));
    }

    @PostMapping("/api/internal/v1/payment/merchant-routing/publishProfile")
    public ServiceResult<RoutingProfileDTO> publishProfile(@Valid @RequestBody RoutingProfilePublishCommand command) {
        return ServiceResult.success(profiles.publish(command));
    }
}
