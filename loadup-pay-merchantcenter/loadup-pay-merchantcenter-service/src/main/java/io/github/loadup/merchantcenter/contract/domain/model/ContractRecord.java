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
import java.time.LocalDateTime;

/**
 * Persisted contract header and lifecycle state.
 *
 * @param id contract id
 * @param merchantId merchant id
 * @param productId scope key the contract applies to
 * @param planVersionId sales plan version the contract was signed from
 * @param status contract status
 * @param generation optimistic-lock generation
 * @param requestKey idempotency key of the creating request
 * @param requestDigest digest of the creating request
 * @param createdBy actor that created the contract
 * @param createdAt time the contract was created
 */
public record ContractRecord(
        String id,
        String merchantId,
        String productId,
        String planVersionId,
        ContractStatus status,
        long generation,
        int activeRevision,
        String requestKey,
        String requestDigest,
        String createdBy,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
