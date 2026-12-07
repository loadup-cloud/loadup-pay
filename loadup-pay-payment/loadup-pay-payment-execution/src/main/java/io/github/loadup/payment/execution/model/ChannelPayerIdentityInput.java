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

import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PayerIdentityType;
import io.github.loadup.contracts.payment.PaymentBrand;
import java.util.Objects;

/**
 * Prepared payment input identifying the payer by a channel identity.
 *
 * @param channel payment brand
 * @param identityType payer identity type
 * @param identifier payer identifier value
 * @param appScope app scope the identity belongs to
 */
public record ChannelPayerIdentityInput(
        PaymentBrand channel,
        PayerIdentityType identityType,
        @DiagnosticHidden String identifier,
        String appScope) implements ChannelPaymentInput {
    public ChannelPayerIdentityInput {
        Objects.requireNonNull(channel);
        Objects.requireNonNull(identityType);
        DomainChecks.text(identifier, 128);
        DomainChecks.text(appScope, 64);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
