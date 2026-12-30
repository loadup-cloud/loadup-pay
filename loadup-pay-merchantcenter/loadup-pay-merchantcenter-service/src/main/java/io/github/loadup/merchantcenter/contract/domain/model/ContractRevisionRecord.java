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
 * Persisted immutable revision of a contract snapshot.
 *
 * @param id revision row id
 * @param contractId contract id
 * @param revision revision number
 * @param snapshot serialized contract snapshot
 * @param snapshotHash hash of the snapshot
 * @param createdAt time the revision was created
 * @param updatedAt time the revision row was last updated
 */
public record ContractRevisionRecord(
        String id,
        String contractId,
        int revision,
        String planVersionId,
        String requestKey,
        String requestDigest,
        String signedBy,
        String snapshot,
        String snapshotHash,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
