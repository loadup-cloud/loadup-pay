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

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentAmounts;

/**
 * Intent to pay part or all of an order allocation.
 *
 * @param allocationId allocation id
 * @param paymentId payment id
 * @param actorScope caller actor scope
 * @param actionKey caller action key
 * @param requestDigest digest of the payment request
 * @param amount payment amount
 */
public record PaymentIntent(
        String allocationId,
        String paymentId,
        String actorScope,
        String actionKey,
        String requestDigest,
        Money amount) {
    public PaymentIntent {
        DomainChecks.id(allocationId);
        DomainChecks.id(paymentId);
        DomainChecks.text(actorScope, 128);
        DomainChecks.text(actionKey, 128);
        DomainChecks.text(requestDigest, 64);
        PaymentAmounts.cnyAmount(amount);
        require(amount.getCent() > 0, INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
