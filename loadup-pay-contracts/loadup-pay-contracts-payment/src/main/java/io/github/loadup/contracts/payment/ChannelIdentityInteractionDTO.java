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
package io.github.loadup.contracts.payment;

import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Payer identity resolved by the merchant's server for a channel JSAPI payment.
 *
 * @param channel payment channel
 * @param identifier resolved channel payer identifier; never an OAuth authorization code, and
 *     hidden from diagnostics
 * @param appScope application scope the identifier belongs to
 * @param identityType type of the resolved payer identifier
 */
public record ChannelIdentityInteractionDTO(
        @Schema(description = "Channel") @NotNull PaymentBrand channel,

        @Schema(
                description = "Resolved channel payer identifier; never an OAuth authorization code",
                accessMode = Schema.AccessMode.WRITE_ONLY)
        @NotBlank @Size(max = 128) @DiagnosticHidden
        String identifier,

        @Schema(description = "App scope") @NotBlank @Size(max = 64) String appScope,

        @Schema(description = "Resolved payer identifier type") @NotNull PayerIdentityType identityType)
        implements PaymentInteractionDTO {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
