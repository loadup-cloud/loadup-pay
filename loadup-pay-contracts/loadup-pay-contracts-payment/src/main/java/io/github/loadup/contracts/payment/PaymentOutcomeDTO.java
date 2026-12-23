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
package io.github.loadup.contracts.payment;

import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;

/** A consistent authoritative payment and its persistent execution gate. */
public record PaymentOutcomeDTO(
        @Schema(description = "Authoritative persisted payment") @NotNull @Valid PaymentExecutionDTO payment,

        @Schema(description = "The payment execution gate is persistently fenced")
        boolean executionFenced,

        @Schema(description = "Original limit operation id") String operationId,
        @Schema(description = "Collecting merchant id") String payeeMerchantId,

        @Schema(description = "Verified channel collection time, required for SUCCEEDED only")
        OffsetDateTime succeededAt) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
