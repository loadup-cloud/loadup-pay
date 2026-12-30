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
package io.github.loadup.merchantcenter.contract.infrastructure.converter;

import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.merchantcenter.contract.domain.model.PolicyPublication;
import io.github.loadup.merchantcenter.contract.infrastructure.dataobject.ContractLimitPublicationDO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps policy publication rows to and from domain models. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface PolicyPublicationStorageConverter {
    // A domain transition, falsely detected as a fluent setter by MapStruct 1.6.
    @Mapping(target = "publishing", ignore = true)
    PolicyPublication toModel(ContractLimitPublicationDO row);

    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    ContractLimitPublicationDO toDO(PolicyPublication value);
}
