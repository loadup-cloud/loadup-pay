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
package io.github.loadup.merchantcenter.client.contract.query;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.merchantcenter.client.contract.dto.ValueDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;

/**
 * Resolves one contract item against transaction facts.
 *
 * @param merchantId merchant id
 * @param productId product identifier
 * @param itemKey item key to resolve
 * @param transactionFacts typed transaction facts
 */
public record ContractResolveQuery(
        @Schema(description = "Merchant identifier") @NotBlank String merchantId,

        @Schema(description = "Product identifier") @NotBlank String productId,

        @Schema(description = "Item key") @NotBlank String itemKey,

        @Schema(description = "Transaction facts") @NotNull @Size(max = 256) Map<String, ValueDTO> transactionFacts) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
