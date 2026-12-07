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
 * Adjustment applied to an order fee.
 *
 * @param id adjustment id
 * @param feeId fee id
 * @param orderId order id
 * @param triggerKey key of the event that triggered the adjustment
 * @param adjustment adjustment amount
 * @param refundSourceVersion source version of the refund that triggered the adjustment
 */
public record FeeAdjustment(
        String id, String feeId, String orderId, String triggerKey, Money adjustment, long refundSourceVersion) {
    public FeeAdjustment {
        DomainChecks.id(id);
        DomainChecks.id(feeId);
        DomainChecks.id(orderId);
        DomainChecks.text(triggerKey, 128);
        PaymentAmounts.cnyAmount(adjustment);
        require(refundSourceVersion >= 0, INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
