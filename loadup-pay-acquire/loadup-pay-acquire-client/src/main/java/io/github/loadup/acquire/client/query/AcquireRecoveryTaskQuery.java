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
package io.github.loadup.acquire.client.query;

import io.github.loadup.acquire.client.enums.AcquireRecoveryKind;
import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * Identifies one acquiring recovery task by kind, subject and generation.
 *
 * @param kind allow-listed acquiring recovery task kind
 * @param subjectId original payment id for {@code PAYMENT_ALLOCATION}, native task id for refund and order projection tasks, otherwise order id
 * @param generation original task generation; zero for refund and order projection tasks, deadline versions begin at one
 */
public record AcquireRecoveryTaskQuery(
        @Schema(description = "Allow-listed acquiring recovery task kind") @NotNull AcquireRecoveryKind kind,

        @Schema(
                description =
                        "Original payment id for PAYMENT_ALLOCATION, native task id for refund and order projection tasks, otherwise order id")
        @NotBlank @Size(max = 64) String subjectId,

        @Schema(
                description =
                        "Original task generation; zero for refund and order projection tasks, deadline versions begin at one")
        @NotNull @PositiveOrZero Long generation) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
