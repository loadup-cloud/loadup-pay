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
package io.github.loadup.merchantcenter.client.dto;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.merchantcenter.client.enums.GrantState;
import io.github.loadup.merchantcenter.client.enums.MerchantAction;
import io.github.loadup.merchantcenter.client.enums.PrincipalType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

/**
 * Grant that allows a principal to perform an action for a payee merchant.
 *
 * @param id grant id
 * @param principalType principal type
 * @param principalId principal id
 * @param payeeMerchantId payee merchant id
 * @param relationshipId relationship the grant derives from, or {@code null}
 * @param action granted action
 * @param state lifecycle state
 * @param validFrom validity start in the business zone
 * @param validTo validity end in the business zone
 * @param version grant version
 */
public record MerchantActionGrantDTO(
        @Schema(description = "Id") @Size(max = 64) String id,
        @Schema(description = "Principal type") PrincipalType principalType,

        @Schema(description = "Principal id") @Size(max = 128) String principalId,

        @Schema(description = "Payee merchant id") @Size(max = 64) String payeeMerchantId,

        @Schema(description = "Relationship id") @Size(max = 64) String relationshipId,

        @Schema(description = "Action") MerchantAction action,
        @Schema(description = "Lifecycle state") @NotNull GrantState state,
        @Schema(description = "Valid from") OffsetDateTime validFrom,
        @Schema(description = "Valid to") OffsetDateTime validTo,
        @Schema(description = "Version") long version) {
    public MerchantActionGrantDTO {
        if (validFrom != null) {
            validFrom = validFrom.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
        if (validTo != null) {
            validTo = validTo.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
