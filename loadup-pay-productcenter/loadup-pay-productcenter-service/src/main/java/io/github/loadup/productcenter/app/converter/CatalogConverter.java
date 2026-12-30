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
package io.github.loadup.productcenter.app.converter;

import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.contracts.commercial.plan.ParameterDefinition;
import io.github.loadup.productcenter.app.support.ContractMappingSupport;
import io.github.loadup.productcenter.client.dto.CatalogDefinitions;
import io.github.loadup.productcenter.client.dto.CatalogVersionDTO;
import io.github.loadup.productcenter.domain.model.CatalogEntry;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps catalog content and parameter definitions. */
@Mapper(config = LoadUpMapStructConfig.class, uses = ContractMappingSupport.class)
public interface CatalogConverter {
    @Mapping(target = "definition", source = "content")
    CatalogVersionDTO toCatalog(CatalogEntry source);

    @Mapping(
            target = "defaultValue",
            expression = "java(ContractMappingSupport.value(source.type(),source.defaultValue()))")
    @Mapping(
            target = "allowedValues",
            expression = "java(ContractMappingSupport.values(source.type(),source.allowedValues()))")
    @Mapping(target = "editableLayers", expression = "java(ContractMappingSupport.layers(source.editableLayers()))")
    ParameterDefinition toParameter(CatalogDefinitions.Parameter source);
}
