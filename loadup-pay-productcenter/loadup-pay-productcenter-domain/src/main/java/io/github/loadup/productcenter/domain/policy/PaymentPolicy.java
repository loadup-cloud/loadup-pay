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

/**
 * Payment amount and count policy.
 *
 * @param minAmountMinor minimum payment amount in minor units
 * @param maxAmountMinor maximum payment amount in minor units
 * @param maxSuccessfulPayments maximum number of successful payments, when bounded
 * @param allowExactRemainderBelowMin whether an exact remainder below the minimum is accepted
 */
public record PaymentPolicy(
        long minAmountMinor, long maxAmountMinor, Integer maxSuccessfulPayments, boolean allowExactRemainderBelowMin) {
    public PaymentPolicy {
        PolicyChecks.require(minAmountMinor > 0
                && maxAmountMinor >= minAmountMinor
                && (maxSuccessfulPayments == null || maxSuccessfulPayments > 0));
    }
}
