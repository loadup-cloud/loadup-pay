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
package io.github.loadup.acquire.client.command;

import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Closes an order durably.
 *
 * @param id order id
 * @param requestKey close idempotency key; reuse it while closure is pending
 * @param reasonCode reason code
 */
public record AcquireOrderCloseCommand(
        @Schema(description = "Original order id") @NotBlank @Size(max = 64) String id,

        @Schema(description = "Original close request key; reuse it while closure is pending")
        @NotBlank @Size(max = 128) String requestKey,

        @Schema(description = "Reason code") @NotBlank @Size(max = 64) String reasonCode) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
