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
package io.github.loadup.merchantcenter.client.query;

import io.github.loadup.commons.dto.PageQuery;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.merchantcenter.client.error.MerchantResultCodeEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Filtered page of merchants.
 *
 * @param merchantCode merchant code filter
 * @param name name filter
 * @param status lifecycle status filter
 * @param page one-based page number
 * @param size page size, at most 100
 */
public record MerchantPageQuery(
        @Schema(description = "Exact merchant id") @Size(max = 64) String merchantId,

        @Schema(description = "Short name substring") @Size(max = 100) String shortName,

        @Pattern(regexp = "ENTERPRISE|SELF_EMPLOYED|INDIVIDUAL|") String type,

        @Size(max = 64) String industry,
        @Size(max = 2) String country,
        @Size(max = 64) String province,
        @Size(max = 64) String city,

        @Schema(description = "Merchant code") @Size(max = 64) String merchantCode,

        @Schema(description = "Name") @Size(max = 200) String name,

        @Schema(description = "Current lifecycle status") @Pattern(regexp = "ACTIVE|INACTIVE|") String status,

        @Schema(description = "Page number, starting at 1", minimum = "1", defaultValue = "1") @Min(1) Integer page,

        @Schema(
                description = "Page size; list queries allow at most 100",
                minimum = "1",
                maximum = "100",
                defaultValue = "20")
        @Min(1) @Max(100) Integer size) {
    public MerchantPageQuery {
        var pagination = PageQuery.normalized(page, size, MerchantResultCodeEnum.INVALID_PAGE);
        page = pagination.page();
        size = pagination.size();
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
