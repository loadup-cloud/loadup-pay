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
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;

/**
 * Alipay account identity bound to a channel account.
 *
 * @param appId Alipay app id
 * @param sellerId Alipay seller id
 * @param operatorAppId operator app id for service-provider access
 * @param authorizationReference reference to the stored authorization
 * @param authorizationVersion version of the stored authorization
 */
public record AlipayAccountIdentity(
        String appId,
        String sellerId,
        String operatorAppId,
        @DiagnosticHidden String authorizationReference,
        @DiagnosticHidden String authorizationVersion)
        implements ChannelAccountIdentity {
    public AlipayAccountIdentity {
        DomainChecks.text(appId, 32);
        DomainChecks.text(sellerId, 32);
        if (operatorAppId != null) {
            DomainChecks.text(operatorAppId, 32);
        }
        require((authorizationReference == null) == (authorizationVersion == null), INVALID_ARGUMENT);
        if (authorizationReference != null) {
            DomainChecks.text(authorizationReference, 128);
            DomainChecks.id(authorizationVersion);
        }
    }

    @Override
    public PaymentBrand channel() {
        return PaymentBrand.ALIPAY;
    }

    @Override
    public AccessMode accessMode() {
        return authorizationReference == null ? AccessMode.DIRECT : AccessMode.SERVICE_PROVIDER;
    }

    @Override
    public String collectingAccountId() {
        return sellerId;
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
