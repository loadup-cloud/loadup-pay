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
package io.github.loadup.limitcenter.domain.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.commercial.limit.LimitMetric;
import io.github.loadup.contracts.commercial.limit.LimitWindowType;
import java.time.DayOfWeek;
import java.util.Objects;

/**
 * Limit rule applied to one merchant scope.
 *
 * @param ruleScopeId rule scope id
 * @param merchantId merchant id
 * @param metric metered metric
 * @param currency ISO 4217 currency code
 * @param window counting window
 * @param weekStart weekday the counting week starts on
 * @param threshold limit threshold
 * @param enforcementEnabled whether the threshold blocks operations
 * @param meteringEnabled whether usage is metered
 */
public record LimitRule(
        String ruleScopeId,
        String merchantId,
        LimitMetric metric,
        String currency,
        LimitWindowType window,
        DayOfWeek weekStart,
        long threshold,
        boolean enforcementEnabled,
        boolean meteringEnabled) {
    public LimitRule {
        DomainChecks.id(ruleScopeId);
        DomainChecks.id(merchantId);
        Objects.requireNonNull(metric);
        Objects.requireNonNull(window);
        Objects.requireNonNull(weekStart);
        require("CNY".equals(currency) && threshold >= 0 && meteringEnabled, INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
