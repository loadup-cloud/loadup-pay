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
import java.time.OffsetDateTime;

/**
 * Publication of a contract's limit policy to the limit center.
 *
 * @param publicationId publication id
 * @param contractId source contract id
 * @param contractRevision source contract revision
 * @param snapshotHash framework source snapshot hash
 * @param payeeMerchantId payee merchant id
 * @param productId source product scope
 * @param policyId immutable limit policy id
 * @param policyVersion immutable limit policy revision
 * @param policyHash canonical policy SHA-256
 * @param state local publication state: {@code INIT}, {@code PUBLISHING} or {@code ACTIVE}
 * @param activatedAt authenticated limit center activation time
 * @param outboxEventId stable framework outbox id
 * @param deliveryStatus outbox delivery status
 * @param attempts delivery attempts while the task is retained
 */
/**
 * Published limit policy together with its activation state.
 *
 * @param publicationId publication identifier
 * @param contractId source contract
 * @param contractRevision source contract revision
 * @param snapshotHash framework source snapshot hash
 * @param payeeMerchantId payee merchant
 * @param productId source product scope
 * @param policyId immutable limit policy id
 * @param policyVersion immutable limit policy revision
 * @param policyHash canonical policy SHA-256
 * @param state local INIT, PUBLISHING or ACTIVE state
 * @param activatedAt original authenticated limitcenter activation time
 * @param outboxEventId stable framework outbox identifier
 * @param deliveryStatus outbox PENDING, RUNNING, SUCCEEDED or FAILED status
 * @param attempts delivery attempts while the task is retained
 */
public record LimitPolicyPublicationDTO(
        @Schema(description = "Publication identifier") String publicationId,
        @Schema(description = "Source contract") String contractId,
        @Schema(description = "Source contract revision") int contractRevision,

        @Schema(description = "Framework source snapshot hash")
        String snapshotHash,

        @Schema(description = "Payee merchant") String payeeMerchantId,
        @Schema(description = "Source product scope") String productId,
        @Schema(description = "Immutable limit policy") String policyId,

        @Schema(description = "Immutable limit policy revision")
        int policyVersion,

        @Schema(description = "Canonical policy SHA-256") String policyHash,

        @Schema(description = "Local INIT, PUBLISHING or ACTIVE state")
        String state,

        @Schema(description = "Original authenticated limitcenter activation time")
        OffsetDateTime activatedAt,

        @Schema(description = "Stable framework Outbox identifier")
        String outboxEventId,

        @Schema(description = "Outbox PENDING, RUNNING, SUCCEEDED, FAILED or REUSED without a new task")
        String deliveryStatus,

        @Schema(description = "Delivery attempts while the task is retained")
        Integer attempts) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
