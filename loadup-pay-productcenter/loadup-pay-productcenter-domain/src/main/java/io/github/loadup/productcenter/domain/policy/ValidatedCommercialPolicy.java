/*
 * Copyright (C) 2026 LoadUp Cloud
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
package io.github.loadup.productcenter.domain.policy;

import io.github.loadup.productcenter.domain.model.ResolvedConfiguration;

/**
 * Complete commercial policy; provenance remains attached to the resolved input, outside the public
 * terms schema.
 */
public record ValidatedCommercialPolicy(
        OrderPolicy order,
        PaymentPolicy payment,
        FeePolicy fee,
        RefundPolicy refund,
        NotificationPolicy notification,
        LimitPolicy limits,
        ChannelPolicy channels,
        CheckoutPolicy checkout,
        String returnTargetCode,
        ResolvedConfiguration source) {
    public ValidatedCommercialPolicy {
        PolicyChecks.require(order != null
                && payment != null
                && fee != null
                && refund != null
                && notification != null
                && limits != null
                && channels != null
                && checkout != null
                && source != null
                && PolicyChecks.requiredText(returnTargetCode, 128));
    }
}
