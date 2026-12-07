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
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Recovers an existing merchant payment action without reserving another amount.
 *
 * @param orderId order id
 * @param actionKey original action key
 * @param amountMinor amount in CNY minor units
 * @param choice original payment choice; never supplies or replaces payer interaction
 */
public record PaymentRecoverCommand(
        @Schema(description = "Order id") @NotBlank @Size(max = 64) String orderId,

        @Schema(description = "Action key") @NotBlank @Size(max = 128) String actionKey,

        @Schema(description = "Amount minor") @Positive long amountMinor,

        @Schema(description = "Original merchant payment choice; recovery never supplies or replaces payer interaction")
        @NotNull @Valid PaymentChoiceDTO choice) {

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
