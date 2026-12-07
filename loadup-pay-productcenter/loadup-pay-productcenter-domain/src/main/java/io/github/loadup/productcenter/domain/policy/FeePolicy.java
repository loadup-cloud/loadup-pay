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
package io.github.loadup.productcenter.domain.policy;

import io.github.loadup.contracts.commercial.terms.FeeRefundPolicy;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Fee calculation policy.
 *
 * @param rate proportional fee rate
 * @param fixedMinor fixed fee in minor units
 * @param rounding rounding applied to computed fees
 * @param minimumMinor minimum fee in minor units
 * @param maximumMinor maximum fee in minor units, when bounded
 * @param refundPolicy fee refund policy
 */
public record FeePolicy(
        BigDecimal rate,
        long fixedMinor,
        RoundingMode rounding,
        long minimumMinor,
        Long maximumMinor,
        FeeRefundPolicy refundPolicy) {
    public FeePolicy {
        PolicyChecks.require(rate != null
                && rate.signum() >= 0
                && fixedMinor >= 0
                && minimumMinor >= 0
                && (maximumMinor == null || maximumMinor >= minimumMinor)
                && rounding != null
                && rounding != RoundingMode.UNNECESSARY
                && refundPolicy != null);
    }
}
