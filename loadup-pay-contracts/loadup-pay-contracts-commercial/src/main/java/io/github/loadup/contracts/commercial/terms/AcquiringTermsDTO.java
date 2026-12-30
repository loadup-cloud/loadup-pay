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

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Compiled acquiring terms offered to an admitted order.
 *
 * <p>This is an immutable cross-service contract: consumers must interpret the content according
 * to {@code schemaVersion} and must not mutate or re-derive the nested sections.
 *
 * @param schemaVersion version of the terms schema
 * @param order order constraints
 * @param payment payment constraints
 * @param fee fee calculation terms
 * @param refund refund constraints
 * @param notification notification delivery terms
 * @param limits referenced limit policy revision
 * @param capabilities channels and payment methods the merchant may use
 * @param routingProfileRef reference to the versioned channel routing profile
 * @param returnTargetCode approved cashier return target code
 * @param storeId optional frozen store; omit absent values to retain the v2 snapshot digest
 */
public record AcquiringTermsDTO(
        @Schema(description = "Schema version") @Positive int schemaVersion,
        @NotBlank @Size(max = 64) String productId,
        @Valid @NotNull CheckoutTermsDTO checkout,
        @Schema(description = "Order") @Valid @NotNull OrderTermsDTO order,
        @Schema(description = "Payment") @Valid @NotNull PaymentTermsDTO payment,
        @Schema(description = "Fee") @Valid @NotNull FeeTermsDTO fee,
        @Schema(description = "Refund") @Valid @NotNull RefundTermsDTO refund,

        @Schema(description = "Notification") @Valid @NotNull NotificationTermsDTO notification,

        @Schema(description = "Limits") @Valid @NotNull LimitPolicyRefDTO limits,

        @Schema(description = "Capabilities") @NotEmpty List<@Valid ChannelCapabilityDTO> capabilities,

        @Schema(description = "Versioned routing profile reference") @NotBlank @Size(max = 128) String routingProfileRef,

        @Schema(description = "Approved cashier return target code") @NotBlank @Size(max = 128) String returnTargetCode,

        @Schema(description = "Merchant store id") @Size(min = 1, max = 64) @JsonInclude(JsonInclude.Include.NON_NULL)
        String storeId,

        @JsonInclude(JsonInclude.Include.NON_NULL) String storeCode,
        @JsonInclude(JsonInclude.Include.NON_NULL) String storeName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String merchantCode,
        @JsonInclude(JsonInclude.Include.NON_NULL) String merchantName) {
    public AcquiringTermsDTO {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
