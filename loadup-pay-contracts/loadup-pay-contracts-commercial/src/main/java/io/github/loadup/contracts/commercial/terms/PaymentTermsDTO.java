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
import jakarta.validation.constraints.Positive;

/**
 * Per-payment amount and count constraints.
 *
 * <p>{@code maxAmountMinor} must not be below {@code minAmountMinor}.
 *
 * @param minAmountMinor minimum amount of a single payment in CNY minor units
 * @param maxAmountMinor maximum amount of a single payment in CNY minor units
 * @param maxSuccessfulPayments maximum number of successful payments, or {@code null} for no limit
 * @param allowExactRemainderBelowMin whether the final payment may be exactly the remaining amount
 *     even when it falls below {@code minAmountMinor}
 */
public record PaymentTermsDTO(
        @Schema(description = "Min amount minor") @Positive long minAmountMinor,
        @Schema(description = "Max amount minor") @Positive long maxAmountMinor,

        @Schema(description = "Max successful payments") @Positive Integer maxSuccessfulPayments,

        @Schema(description = "Allow exact remainder below min")
        boolean allowExactRemainderBelowMin) {
    public PaymentTermsDTO {
        DomainViolation.require(
                minAmountMinor > 0
                        && maxAmountMinor >= minAmountMinor
                        && (maxSuccessfulPayments == null || maxSuccessfulPayments > 0),
                DomainViolation.Reason.INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
