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
package io.github.loadup.payment.client.dto;

import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/**
 * Published routing profile with its immutable definition.
 *
 * @param id resource id
 * @param spec immutable routing definition
 * @param contentHash canonical definition SHA-256
 * @param publishedAt instant the profile was published
 */
public record RoutingProfileDTO(
        @Schema(description = "Resource id") String id,

        @Schema(description = "Immutable routing definition")
        RoutingProfileSpecDTO spec,

        @Schema(description = "Canonical definition SHA-256")
        String contentHash,

        @Schema(description = "Publication local time") LocalDateTime publishedAt) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
