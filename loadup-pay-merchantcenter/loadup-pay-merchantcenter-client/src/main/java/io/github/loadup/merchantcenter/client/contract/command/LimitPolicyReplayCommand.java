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
package io.github.loadup.merchantcenter.client.contract.command;

import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Replays a failed limit policy publication.
 *
 * @param publicationId publication id
 * @param reason reviewed replay reason persisted in the audit record
 */
public record LimitPolicyReplayCommand(
        @Schema(description = "Publication identifier") @NotBlank @Size(max = 64) String publicationId,

        @Schema(description = "Reviewed replay reason, persisted in the framework audit record")
        @NotBlank @Size(max = 512) String reason) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
