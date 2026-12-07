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
package io.github.loadup.contracts.commercial.limit;

import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * One limit rule inside a policy revision.
 *
 * @param ruleScopeId scope the rule applies to
 * @param merchantId merchant the rule applies to
 * @param metric aggregated metric
 * @param currency currency code; only {@code CNY} is accepted
 * @param window aggregation window
 * @param weekStart first day of the week for {@link LimitWindowType#WEEK} windows, 1 through 7
 * @param threshold maximum allowed metric value within the window
 * @param enforcementEnabled whether requests exceeding the threshold are rejected
 * @param meteringEnabled whether usage is recorded; must be {@code true}
 */
public record LimitRuleDTO(
        @Schema(description = "Rule scope id") @Size(max = 64) @NotBlank String ruleScopeId,

        @Schema(description = "Merchant id") @Size(max = 64) @NotBlank String merchantId,

        @Schema(description = "Metric") @NotNull LimitMetric metric,

        @Schema(description = "Currency") @Size(max = 64) @Pattern(regexp = "CNY") @NotBlank String currency,

        @Schema(description = "Window") @NotNull LimitWindowType window,
        @Schema(description = "Week start") @Min(1) @Max(7) int weekStart,
        @Schema(description = "Threshold") @PositiveOrZero long threshold,
        @Schema(description = "Enforcement enabled") boolean enforcementEnabled,

        @Schema(description = "Metering enabled") @AssertTrue boolean meteringEnabled) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
