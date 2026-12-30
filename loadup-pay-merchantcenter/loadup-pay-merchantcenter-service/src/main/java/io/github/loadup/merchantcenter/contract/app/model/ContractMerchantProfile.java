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
package io.github.loadup.merchantcenter.contract.app.model;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.merchantcenter.client.contract.dto.ValueDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;

/**
 * Merchant facts consulted by catalog eligibility conditions.
 *
 * @param merchantId merchant id
 * @param active whether the merchant is active
 * @param facts typed fact values keyed by fact name
 */
public record ContractMerchantProfile(
        @Schema(description = "Merchant identifier") String merchantId,
        @Schema(description = "Active") boolean active,
        @Schema(description = "Facts") Map<String, ValueDTO> facts) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
