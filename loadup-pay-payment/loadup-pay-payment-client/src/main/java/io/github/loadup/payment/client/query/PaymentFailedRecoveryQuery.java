/*
 * Copyright (C) 2026 LoadUp Cloud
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
package io.github.loadup.payment.client.query;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.payment.client.enums.PaymentRecoveryKind;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Keyset page of failed native tasks for one recovery kind.
 *
 * @param kind recovery task kind
 * @param afterTaskId native task cursor from the previous page
 * @param limit maximum number of tasks to return, between 1 and 100
 */
public record PaymentFailedRecoveryQuery(
        @NotNull PaymentRecoveryKind kind,

        @Schema(description = "Native task cursor from the previous page") @Size(max = 64) String afterTaskId,

        @NotNull @Min(1) @Max(100) Integer limit) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
