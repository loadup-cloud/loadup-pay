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
package io.github.loadup.payment.execution.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentMethod;
import java.util.Objects;

/**
 * Payment prepared for submission to a channel.
 *
 * @param identity channel payment identity
 * @param amount payment amount
 * @param method payment method
 * @param executionEpoch execution epoch fencing the submission
 * @param preparedInputRef reference to the prepared channel input
 */
public record PreparedChannelPayment(
        ChannelPaymentIdentity identity,
        Money amount,
        PaymentMethod method,
        long executionEpoch,
        @DiagnosticHidden String preparedInputRef)
        implements ChannelPaymentExecution {
    public PreparedChannelPayment {
        Objects.requireNonNull(identity);
        PaymentAmounts.cnyAmount(amount);
        Objects.requireNonNull(method);
        require(amount.getCent() > 0 && executionEpoch > 0, INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
