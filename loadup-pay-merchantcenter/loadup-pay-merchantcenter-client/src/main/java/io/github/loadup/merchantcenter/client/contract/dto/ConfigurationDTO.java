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
import java.util.Map;

/**
 * Resolved configuration values together with their origins.
 *
 * @param values resolved values keyed by configuration key
 * @param origins origin of each value keyed by configuration key
 */
public record ConfigurationDTO(
        @Schema(description = "Values") Map<String, ValueDTO> values,
        @Schema(description = "Origins") Map<String, OriginDTO> origins) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }

    public record OriginDTO(String layer, String sourceCode, int sourceVersion) {}
}
