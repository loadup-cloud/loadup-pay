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
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * Changes a merchant contract's lifecycle status.
 *
 * @param id contract id
 * @param expectedGeneration expected contract generation
 * @param status new lifecycle status
 */
public record ContractStatusCommand(
        @Schema(description = "Resource identifier") @NotBlank String id,

        @Schema(description = "Expected generation") @Min(1) long expectedGeneration,

        @Schema(description = "Current lifecycle status") @NotBlank String status) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
