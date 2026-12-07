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
package io.github.loadup.payment.client.command;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.payment.client.dto.RoutingProfileSpecDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Publishes a new immutable routing profile version.
 *
 * @param spec immutable routing definition
 * @param requestKey caller-scoped publish idempotency key
 */
public record RoutingProfilePublishCommand(
        @Schema(description = "Immutable routing definition") @NotNull @Valid RoutingProfileSpecDTO spec,

        @Schema(description = "Caller-scoped publish idempotency key") @NotBlank @Size(max = 128) String requestKey) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
