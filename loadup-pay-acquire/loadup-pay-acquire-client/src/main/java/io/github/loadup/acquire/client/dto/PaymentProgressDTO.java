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
package io.github.loadup.acquire.client.dto;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;

/**
 * Persisted payment together with the order state observed after convergence.
 *
 * @param payment persisted payment, or {@code null} when a trusted close receipt proves it was never
 *     accepted
 * @param order current order
 */
public record PaymentProgressDTO(
        @Schema(description = "Persisted payment; null when a trusted close receipt proves it was never accepted")
        @Valid PaymentExecutionDTO payment,

        @Schema(description = "Order") @Valid AcquireOrderDTO order) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
