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
package io.github.loadup.payment.infrastructure.converter;

import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.payment.domain.model.RoutingProfile;
import io.github.loadup.payment.domain.model.RoutingProfileSpec;
import io.github.loadup.payment.infrastructure.dataobject.RoutingProfileDO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps routing profile rows to and from their domain representation. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface RoutingProfileStorageConverter {
    @Mapping(target = "spec", source = "spec")
    RoutingProfile toDomain(RoutingProfileDO row, RoutingProfileSpec spec);

    @Mapping(target = "profileRef", source = "value.spec.profileRef")
    @Mapping(target = "payeeMerchantId", source = "value.spec.payeeMerchantId")
    @Mapping(target = "specPayload", source = "payload")
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    RoutingProfileDO toDO(RoutingProfile value, String payload);
}
