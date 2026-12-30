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
package io.github.loadup.merchantcenter.client.contract.dto;

import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One product granted by a merchant contract.
 *
 * @param productCode product code
 * @param productVersion product version
 * @param capabilityCode capability code
 * @param configuration resolved configuration for this product
 */
public record ContractItemDTO(
        @Schema(description = "Product code") String productCode,
        @Schema(description = "Product version") int productVersion,
        @Schema(description = "Capability code") String capabilityCode,
        @Schema(description = "Configuration") ConfigurationDTO configuration) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
