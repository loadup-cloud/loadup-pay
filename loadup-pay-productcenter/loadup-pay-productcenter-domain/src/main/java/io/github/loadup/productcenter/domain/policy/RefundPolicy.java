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

import io.github.loadup.contracts.commercial.terms.RefundAllocationPolicy;

/**
 * Refund enablement and allocation policy.
 *
 * @param enabled whether refunds are enabled
 * @param partialAllowed whether partial refunds are allowed
 * @param windowSeconds refund window in seconds
 * @param allocationPolicy policy that allocates refunds across payments
 */
public record RefundPolicy(
        boolean enabled, boolean partialAllowed, long windowSeconds, RefundAllocationPolicy allocationPolicy) {
    public RefundPolicy {
        PolicyChecks.require(windowSeconds > 0 && allocationPolicy != null);
    }
}
