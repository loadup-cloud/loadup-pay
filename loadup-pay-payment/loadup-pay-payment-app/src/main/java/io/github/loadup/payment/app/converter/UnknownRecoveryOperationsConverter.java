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

import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.payment.app.model.UnknownRecoveryEntry;
import io.github.loadup.payment.client.dto.PaymentUnknownRecoveryDTO;
import io.github.loadup.payment.client.enums.PaymentRecoveryAttentionLevel;
import io.github.loadup.payment.domain.policy.RecoveryEscalationPolicy;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps unknown recovery entries and escalation levels to operator DTOs. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface UnknownRecoveryOperationsConverter {
    @Mapping(target = "attentionLevel", source = "level")
    @Mapping(target = "ageSeconds", source = "ageSeconds")
    PaymentUnknownRecoveryDTO toDTO(UnknownRecoveryEntry value, RecoveryEscalationPolicy.Level level, long ageSeconds);

    RecoveryEscalationPolicy.Level toLevel(PaymentRecoveryAttentionLevel value);

    default OffsetDateTime external(LocalDateTime value) {
        return value == null ? null : BusinessTime.external(value);
    }
}
