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
package io.github.loadup.merchantcenter.contract.app.model;

import io.github.loadup.commons.json.ToStringAsJson;
import java.time.LocalDateTime;

/**
 * Persistence header of a merchant contract.
 *
 * @param id contract id
 * @param merchantId merchant id
 * @param productId product identifier
 * @param planVersionId plan version id the contract was created from
 * @param status contract status
 * @param generation contract generation
 * @param requestKey idempotency key of the originating request
 * @param requestDigest digest of the originating request
 * @param createdBy creator
 * @param createdAt creation time in the application local zone
 * @param updatedAt last update time in the application local zone
 */
/**
 * Persisted contract header used by transactional contract operations.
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
 * @param createdAt creation time in the application local time zone
 * @param updatedAt last update time in the application local time zone
 */
public record ContractPersistenceHeader(
        String id,
        String merchantId,
        String productId,
        String planVersionId,
        String status,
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
