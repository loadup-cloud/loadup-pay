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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Facts required to settle a payment against a merchant limit operation.
 *
 * @param payment authoritative payment snapshot
 * @param limitOperationId original merchant limit operation id
 * @param payeeMerchantId collecting merchant id
 * @param executionFenced whether the persistent single-payment execution gate is fenced
 */
public record PaymentSettlementFactsDTO(
        @Schema(description = "Authoritative payment snapshot") @NotNull @Valid PaymentExecutionDTO payment,

        @Schema(description = "Original merchant limit operation") @NotBlank @Size(max = 64) String limitOperationId,

        @Schema(description = "Collecting merchant") @NotBlank @Size(max = 64) String payeeMerchantId,

        @Schema(description = "The persistent single-payment execution gate is fenced")
        boolean executionFenced) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
