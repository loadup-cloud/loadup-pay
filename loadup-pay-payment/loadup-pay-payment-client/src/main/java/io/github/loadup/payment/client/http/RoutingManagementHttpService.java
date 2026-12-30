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
package io.github.loadup.payment.client.http;

import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.payment.client.command.ChannelBindingPublishCommand;
import io.github.loadup.payment.client.command.ChannelBindingRevokeCommand;
import io.github.loadup.payment.client.command.ChannelBindingSuspendCommand;
import io.github.loadup.payment.client.command.RoutingProfilePublishCommand;
import io.github.loadup.payment.client.dto.ChannelBindingChangeDTO;
import io.github.loadup.payment.client.dto.ChannelBindingDTO;
import io.github.loadup.payment.client.dto.RoutingProfileDTO;
import io.github.loadup.payment.client.query.MerchantRoutingQuery;
import io.github.loadup.payment.client.query.RoutingProfileDetailQuery;
import java.util.List;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PostExchange;

public interface RoutingManagementHttpService {
    String PATH = "/api/internal/v1/payment/routing-profiles/detail";

    @PostExchange(PATH)
    ServiceResult<RoutingProfileDTO> detail(@RequestBody RoutingProfileDetailQuery query);

    @PostExchange("/api/internal/v1/payment/merchant-routing/accounts")
    ServiceResult<List<ChannelBindingDTO>> accounts(@RequestBody MerchantRoutingQuery command);

    @PostExchange("/api/internal/v1/payment/merchant-routing/references")
    ServiceResult<List<String>> references(@RequestBody MerchantRoutingQuery command);

    @PostExchange("/api/internal/v1/payment/merchant-routing/publishAccount")
    ServiceResult<ChannelBindingChangeDTO> publishAccount(@RequestBody ChannelBindingPublishCommand command);

    @PostExchange("/api/internal/v1/payment/merchant-routing/suspendAccount")
    ServiceResult<ChannelBindingChangeDTO> suspendAccount(@RequestBody ChannelBindingSuspendCommand command);

    @PostExchange("/api/internal/v1/payment/merchant-routing/revokeAccount")
    ServiceResult<ChannelBindingChangeDTO> revokeAccount(@RequestBody ChannelBindingRevokeCommand command);

    @PostExchange("/api/internal/v1/payment/merchant-routing/publishProfile")
    ServiceResult<RoutingProfileDTO> publishProfile(@RequestBody RoutingProfilePublishCommand command);
}
