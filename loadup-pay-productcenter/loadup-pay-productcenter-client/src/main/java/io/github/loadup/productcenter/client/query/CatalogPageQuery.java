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
package io.github.loadup.productcenter.client.query;

import io.github.loadup.commons.dto.PageQuery;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.productcenter.client.error.ContractResultCodeEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * Filtered page of catalog definitions.
 *
 * @param kind task or catalog category
 * @param status lifecycle status filter
 * @param code business code filter
 * @param page one-based page number
 * @param size page size, at most 100
 */
public record CatalogPageQuery(
        @Schema(description = "Task or catalog category") @NotBlank String kind,

        @Schema(description = "Current lifecycle status") String status,
        @Schema(description = "Business code") String code,

        @Schema(description = "Page number, starting at 1", minimum = "1", defaultValue = "1") @Min(1) Integer page,

        @Schema(
                description = "Page size; list queries allow at most 100",
                minimum = "1",
                maximum = "100",
                defaultValue = "20")
        @Min(1) @Max(100) Integer size) {
    public CatalogPageQuery {
        var pagination = PageQuery.normalized(page, size, ContractResultCodeEnum.INVALID_PAGE);
        page = pagination.page();
        size = pagination.size();
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
