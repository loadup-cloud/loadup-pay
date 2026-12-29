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

import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import java.util.Objects;
import java.util.Set;

/** References a channel-specific immutable identity; never a universal channel wire payload. */
public record ChannelBindingRevision(
        String id,
        String payeeMerchantId,
        PaymentBrand channel,
        AccessMode accessMode,
        String accountScopeHash,
        @DiagnosticHidden String credentialReference,
        @DiagnosticHidden String credentialVersion,
        @DiagnosticHidden ChannelAccountIdentity identity,
        Set<PaymentMethod> capabilities) {
    public ChannelBindingRevision {
        DomainChecks.id(id);
        DomainChecks.id(payeeMerchantId);
        Objects.requireNonNull(channel);
        Objects.requireNonNull(accessMode);
        DomainViolation.require(
                accountScopeHash != null && accountScopeHash.matches("[0-9a-f]{64}"),
                DomainViolation.Reason.INVALID_ARGUMENT);
        DomainChecks.text(credentialReference, 128);
        DomainChecks.id(credentialVersion);
        Objects.requireNonNull(identity);
        boolean valid = channel == identity.channel() && accessMode == identity.accessMode();
        DomainViolation.require(valid, DomainViolation.Reason.INVALID_ARGUMENT);
        capabilities = Set.copyOf(capabilities);
        DomainViolation.require(
                channel == PaymentBrand.UNIONPAY
                        ? Set.of(PaymentMethod.H5, PaymentMethod.QR_CODE).containsAll(capabilities)
                        : !capabilities.contains(PaymentMethod.QR_CODE),
                DomainViolation.Reason.INVALID_ARGUMENT);
        DomainViolation.require(!capabilities.isEmpty(), DomainViolation.Reason.INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
