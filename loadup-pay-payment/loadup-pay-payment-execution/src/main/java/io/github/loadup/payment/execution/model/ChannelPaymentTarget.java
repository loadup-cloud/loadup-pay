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

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentMethod;
import java.time.OffsetDateTime;
import java.util.Objects;

/** Original expected payment facts; error responses need not contain an amount. */
public record ChannelPaymentTarget(
        ChannelPaymentIdentity identity, Money amount, OffsetDateTime payableUntil, PaymentMethod method) {
    public ChannelPaymentTarget(ChannelPaymentIdentity identity, Money amount, OffsetDateTime payableUntil) {
        this(identity, amount, payableUntil, null);
    }

    public ChannelPaymentTarget(ChannelPaymentIdentity identity, Money amount) {
        this(identity, amount, null);
    }

    /** Select query validation from the original attempt, independently of other enabled products. */
    public static ChannelPaymentTarget forQuery(ChannelPaymentIdentity identity, Money amount, PaymentMethod method) {
        return new ChannelPaymentTarget(identity, amount, null, Objects.requireNonNull(method));
    }

    public ChannelPaymentTarget {
        Objects.requireNonNull(identity);
        PaymentAmounts.cnyAmount(amount);
        require(amount.getCent() > 0, INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
