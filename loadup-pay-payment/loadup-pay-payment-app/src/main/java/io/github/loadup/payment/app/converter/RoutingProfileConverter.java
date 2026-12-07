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
package io.github.loadup.payment.app.converter;

import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.payment.client.dto.RoutingProfileDTO;
import io.github.loadup.payment.client.dto.RoutingProfileSpecDTO;
import io.github.loadup.payment.client.dto.RoutingRuleDTO;
import io.github.loadup.payment.domain.model.RoutingProfile;
import io.github.loadup.payment.domain.model.RoutingProfileSpec;
import io.github.loadup.payment.domain.model.RoutingRule;
import java.time.LocalDateTime;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps routing profiles, rules and specs to and from their DTOs. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface RoutingProfileConverter {
    RoutingRule toRule(RoutingRuleDTO value);

    RoutingRuleDTO toRuleDTO(RoutingRule value);

    RoutingProfileSpec toSpec(RoutingProfileSpecDTO value);

    RoutingProfileSpecDTO toSpecDTO(RoutingProfileSpec value);

    RoutingProfileDTO toDTO(RoutingProfile value);

    @Mapping(target = "spec", source = "spec")
    RoutingProfile toStored(
            String id,
            RoutingProfileSpec spec,
            String contentHash,
            String callerServiceId,
            String requestKey,
            String requestDigest,
            LocalDateTime publishedAt);
}
