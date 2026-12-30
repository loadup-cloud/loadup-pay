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
package io.github.loadup.merchantcenter.contract.domain.model;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.contracts.commercial.plan.ResolvedConfiguration;

/**
 * Result of evaluating a contract for one catalog item.
 *
 * @param allowed whether the contract permits the item
 * @param reason evaluation outcome
 * @param contractId contract id, when a contract was found
 * @param revision contract revision that produced the decision
 * @param snapshotHash snapshot hash of the evaluated contract
 * @param configuration resolved configuration of the item
 */
public record ContractDecision(
        boolean allowed,
        Reason reason,
        String contractId,
        Integer revision,
        String snapshotHash,
        ResolvedConfiguration configuration) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }

    public enum Reason {
        ALLOWED,
        SUSPENDED,
        TERMINATED,
        NO_EFFECTIVE_REVISION,
        PRODUCT_NOT_SIGNED,
        CONDITION_REJECTED,
        FACTS_INDETERMINATE
    }
}
