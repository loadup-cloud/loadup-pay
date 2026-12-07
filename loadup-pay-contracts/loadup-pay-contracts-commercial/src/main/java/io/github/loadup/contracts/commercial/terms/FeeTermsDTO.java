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

import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Fee calculation terms for a successful payment.
 *
 * <p>The compact constructor rejects negative values and a maximum below the minimum.
 *
 * @param rate proportional fee rate, at least zero
 * @param fixedMinor fixed fee in CNY minor units
 * @param rounding rounding mode applied to the computed fee
 * @param minimumMinor minimum fee in CNY minor units
 * @param maximumMinor maximum fee in CNY minor units, or {@code null} for no cap
 * @param refundPolicy fee handling when the order is refunded
 */
public record FeeTermsDTO(
        @Schema(description = "Rate") @DecimalMin("0") @NotNull BigDecimal rate,

        @Schema(description = "Fixed minor") @PositiveOrZero long fixedMinor,
        @Schema(description = "Rounding") @NotNull RoundingMode rounding,

        @Schema(description = "Minimum minor") @PositiveOrZero long minimumMinor,

        @Schema(description = "Maximum minor") Long maximumMinor,
        @Schema(description = "Refund policy") @NotNull FeeRefundPolicy refundPolicy) {
    public FeeTermsDTO {
        DomainViolation.require(
                rate != null
                        && rate.signum() >= 0
                        && fixedMinor >= 0
                        && minimumMinor >= 0
                        && (maximumMinor == null || maximumMinor >= minimumMinor)
                        && rounding != null
                        && refundPolicy != null,
                DomainViolation.Reason.INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
