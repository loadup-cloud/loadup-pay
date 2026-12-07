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
package io.github.loadup.contracts.commercial.terms;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.Set;

/**
 * Payment capability advertised by one channel under the compiled terms.
 *
 * @param channel payment channel
 * @param accessMode access mode supported by the channel
 * @param methods payment methods available for this channel
 */
public record ChannelCapabilityDTO(
        @Schema(description = "Channel") @NotNull PaymentBrand channel,
        @Schema(description = "Access mode") @NotNull AccessMode accessMode,
        @Schema(description = "Methods") @Valid @NotEmpty Set<PaymentMethod> methods) {
    public ChannelCapabilityDTO {
        methods = methods == null ? Set.of() : Set.copyOf(methods);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
