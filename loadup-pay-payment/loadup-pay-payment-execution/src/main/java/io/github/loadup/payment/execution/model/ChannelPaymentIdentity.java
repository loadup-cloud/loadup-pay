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

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentBrand;
import java.util.Objects;

/**
 * Channel-facing identity of a payment attempt.
 *
 * @param paymentId payment id
 * @param attemptId attempt id
 * @param channel payment brand
 * @param bindingRevisionId frozen binding revision id
 * @param accountScopeHash hash of the channel account scope
 * @param channelRequestNo channel request number
 */
public record ChannelPaymentIdentity(
        String paymentId,
        String attemptId,
        PaymentBrand channel,
        String bindingRevisionId,
        String accountScopeHash,
        String channelRequestNo) {
    public ChannelPaymentIdentity {
        DomainChecks.id(paymentId);
        DomainChecks.id(attemptId);
        DomainChecks.id(bindingRevisionId);
        Objects.requireNonNull(channel);
        DomainChecks.text(accountScopeHash, 64);
        DomainChecks.text(channelRequestNo, 64);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
