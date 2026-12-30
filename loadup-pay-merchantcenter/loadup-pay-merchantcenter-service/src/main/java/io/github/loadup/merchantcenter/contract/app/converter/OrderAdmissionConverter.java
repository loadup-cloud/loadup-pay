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
package io.github.loadup.merchantcenter.contract.app.converter;

import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionDTO;
import io.github.loadup.contracts.commercial.terms.AcquiringTermsDTO;
import io.github.loadup.merchantcenter.contract.domain.model.OrderAdmission;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps order admission models and terms to admission DTOs. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface OrderAdmissionConverter {
    @Mapping(target = "terms", source = "terms")
    @Mapping(target = "admissionId", source = "model.id")
    @Mapping(target = "contractId", source = "model.contract.contractId")
    @Mapping(target = "revision", expression = "java(model.contract() == null ? null : model.contract().revision())")
    @Mapping(
            target = "generation",
            expression = "java(model.contract() == null ? null : model.contract().generation())")
    @Mapping(target = "snapshotHash", source = "model.contract.snapshotHash")
    @Mapping(target = "compiledTermsHash", source = "model.contract.compiledTermsHash")
    OrderAdmissionDTO toDTO(OrderAdmission model, AcquiringTermsDTO terms);

    default OffsetDateTime external(LocalDateTime value) {
        return value == null ? null : BusinessTime.external(value);
    }
}
