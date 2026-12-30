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
package io.github.loadup.merchantcenter.client.contract.dto;

import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * Merchant contract with its current revision metadata.
 *
 * @param id contract id
 * @param merchantId merchant id
 * @param productId product identifier
 * @param planVersionId plan version id
 * @param status contract status
 * @param generation contract generation
 * @param createdAt creation time in the application local zone
 * @param updatedAt last update time in the application local zone
 * @param revision current revision number
 * @param effectiveFrom effective start instant
 * @param effectiveTo effective end instant
 * @param snapshotHash hash of the current snapshot
 * @param items granted products keyed by product code, when included
 */
/**
 * Merchant contract view with its current revision and items.
 *
 * @param id resource identifier
 * @param merchantId merchant identifier
 * @param productId scope key
 * @param planVersionId plan version id
 * @param status current lifecycle status
 * @param generation generation
 * @param createdAt creation time in the application local time zone
 * @param updatedAt last update time in the application local time zone
 * @param revision current revision
 * @param effectiveFrom start of the revision effective period
 * @param effectiveTo end of the revision effective period
 * @param snapshotHash snapshot hash of the current revision
 * @param items contract items keyed by item key
 */
public record MerchantContractDTO(
        @Schema(description = "Resource identifier") String id,
        @Schema(description = "Merchant identifier") String merchantId,
        @Schema(description = "Product identifier") String productId,
        @Schema(description = "Plan version id") String planVersionId,
        @Schema(description = "Current lifecycle status") String status,
        @Schema(description = "Generation") long generation,
        int activeRevision,

        @Schema(description = "Creation time in the application local time zone")
        LocalDateTime createdAt,

        @Schema(description = "Last update time in the application local time zone")
        LocalDateTime updatedAt,

        @Schema(description = "Revision") int revision,
        @Schema(description = "Effective from") Instant effectiveFrom,
        @Schema(description = "Effective to") Instant effectiveTo,
        @Schema(description = "Snapshot hash") String snapshotHash,
        @Schema(description = "Entries on the current page") Map<String, ContractItemDTO> items) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
