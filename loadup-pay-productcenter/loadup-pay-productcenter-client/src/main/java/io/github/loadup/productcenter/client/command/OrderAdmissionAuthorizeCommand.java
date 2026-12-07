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
package io.github.loadup.productcenter.client.command;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

/**
 * Requests admission of one order under the merchant's commercial contract.
 *
 * @param orderId order id
 * @param payeeMerchantId payee merchant id
 * @param productScopeKey product scope key
 * @param requestDigest canonical lower-case SHA-256 of the request
 * @param amountMinor fixed total order amount in CNY fen
 * @param currency currency code
 * @param requestedDueAt requested order checkpoint in the business zone
 */
public record OrderAdmissionAuthorizeCommand(
        @Schema(description = "Order id") @NotBlank @Size(max = 64) String orderId,

        @Schema(description = "Payee merchant id") @NotBlank @Size(max = 64) String payeeMerchantId,

        @Schema(description = "Product scope key") @NotBlank @Size(max = 128) String productScopeKey,

        @Schema(description = "Canonical lower-case SHA-256 request digest") @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String requestDigest,

        @Schema(description = "Fixed total order amount in CNY fen") @Positive long amountMinor,

        @Schema(description = "Currency") @NotBlank @Size(max = 64) @Pattern(regexp = "CNY") String currency,

        @Schema(description = "Requested order checkpoint with an explicit offset and at most microsecond precision")
        OffsetDateTime requestedDueAt) {
    public OrderAdmissionAuthorizeCommand {
        if (requestedDueAt != null) {
            requestedDueAt =
                    requestedDueAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
