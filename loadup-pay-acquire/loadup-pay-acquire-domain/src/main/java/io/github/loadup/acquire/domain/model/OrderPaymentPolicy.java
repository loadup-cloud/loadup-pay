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
package io.github.loadup.acquire.domain.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.AMOUNT_EXCEEDED;
import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.contracts.payment.PaymentAmounts;

/**
 * Rules governing how an order may be paid.
 *
 * @param minAmountMinor minimum payment amount in minor units
 * @param maxAmountMinor maximum payment amount in minor units
 * @param maxSuccessfulPayments maximum number of successful payments; {@code null} means unbounded
 * @param allowExactRemainderBelowMin whether the exact remainder may fall below the minimum
 */
public record OrderPaymentPolicy(
        long minAmountMinor, long maxAmountMinor, Integer maxSuccessfulPayments, boolean allowExactRemainderBelowMin) {
    public OrderPaymentPolicy {
        require(
                minAmountMinor > 0
                        && maxAmountMinor >= minAmountMinor
                        && (maxSuccessfulPayments == null || maxSuccessfulPayments > 0),
                INVALID_ARGUMENT);
    }

    boolean meetsMinimum(long amount, long available, boolean hasReservations) {
        return amount >= minAmountMinor || allowExactRemainderBelowMin && !hasReservations && amount == available;
    }

    void validate(Money payment, long available, long occupiedCount, boolean hasReservations) {
        PaymentAmounts.cnyAmount(payment);
        require(
                payment.getCent() > 0 && payment.getCent() <= available && payment.getCent() <= maxAmountMinor,
                AMOUNT_EXCEEDED);
        require(meetsMinimum(payment.getCent(), available, hasReservations), INVALID_ARGUMENT);
        require(occupiedCount >= 0 && occupiedCount < Integer.MAX_VALUE, AMOUNT_EXCEEDED);
        require(canSettle(available - payment.getCent(), occupiedCount + 1), AMOUNT_EXCEEDED);
    }

    /** Count successes and holds together. A released hold restores both its amount and its slot. */
    public boolean canSettle(long remainingMinor, long occupiedCount) {
        long limit = maxSuccessfulPayments == null ? Integer.MAX_VALUE : maxSuccessfulPayments;
        if (remainingMinor < 0 || occupiedCount < 0 || occupiedCount > limit) {
            return false;
        }
        if (remainingMinor == 0) {
            return true;
        }
        // More payments only raise the minimum total. Divide to avoid overflowing either bound.
        long fewest = 1 + (remainingMinor - 1) / maxAmountMinor;
        return fewest <= limit - occupiedCount
                && (allowExactRemainderBelowMin || fewest <= remainingMinor / minAmountMinor);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
