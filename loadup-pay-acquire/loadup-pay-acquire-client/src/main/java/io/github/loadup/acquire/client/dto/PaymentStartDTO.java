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
import io.github.loadup.contracts.payment.PaymentActionDTO;
import io.github.loadup.contracts.payment.PaymentState;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

/**
 * Accepted payment with the next cashier action.
 *
 * @param orderId order id
 * @param paymentId payment id
 * @param allocationId acquiring allocation id
 * @param state payment state
 * @param action next cashier action
 * @param version payment version
 */
public record PaymentStartDTO(
        @Schema(description = "Order id") @Size(max = 64) String orderId,
        @Schema(description = "Payment id") @Size(max = 64) String paymentId,

        @Schema(description = "Allocation id") @Size(max = 64) String allocationId,

        @Schema(description = "State") PaymentState state,
        @Schema(description = "Action") @Valid PaymentActionDTO action,
        @Schema(description = "Version") long version) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
