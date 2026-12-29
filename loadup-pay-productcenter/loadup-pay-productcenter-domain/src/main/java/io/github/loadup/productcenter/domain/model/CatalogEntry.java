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
package io.github.loadup.productcenter.domain.model;

import io.github.loadup.commons.json.ToStringAsJson;
import java.time.LocalDateTime;

/**
 * Persisted catalog entry for a product, condition, bundle or sales plan.
 *
 * @param id entry id
 * @param kind kind of catalog entry
 * @param code business code of the entry
 * @param version entry version
 * @param status publication status
 * @param rowVersion row version for optimistic concurrency
 * @param content serialized entry content
 * @param updatedBy actor that last updated the entry
 * @param createdAt time the entry was created
 * @param updatedAt time the entry was last updated
 */
public record CatalogEntry(
        String id,
        String productId,
        CatalogKind kind,
        String code,
        int version,
        CatalogStatus status,
        long rowVersion,
        String content,
        String updatedBy,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
