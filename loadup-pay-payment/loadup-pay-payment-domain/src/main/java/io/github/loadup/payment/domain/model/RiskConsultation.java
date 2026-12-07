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
package io.github.loadup.payment.domain.model;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import java.util.Objects;

/**
 * Risk consultation request for one payment attempt.
 *
 * @param operationId operation id
 * @param orderId order id
 * @param paymentId payment id
 * @param attemptId attempt id
 * @param payeeMerchantId payee merchant id
 * @param amount payment amount
 * @param channel payment brand
 */
public record RiskConsultation(
        String operationId,
        String orderId,
        String paymentId,
        String attemptId,
        String payeeMerchantId,
        Money amount,
        PaymentBrand channel) {
    public RiskConsultation {
        DomainChecks.id(operationId);
        DomainChecks.id(orderId);
        DomainChecks.id(paymentId);
        DomainChecks.id(attemptId);
        DomainChecks.id(payeeMerchantId);
        PaymentAmounts.cnyAmount(amount);
        Objects.requireNonNull(channel);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
