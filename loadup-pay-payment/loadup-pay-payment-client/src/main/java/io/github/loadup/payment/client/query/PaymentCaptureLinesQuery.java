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
package io.github.loadup.payment.client.query;

import io.github.loadup.commons.dto.PageQuery;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Pages the lines of one sealed capture.
 *
 * @param captureId original sealed capture id
 * @param page one-based immutable page
 * @param size page size, at most 100
 */
public record PaymentCaptureLinesQuery(
        @Schema(description = "Original sealed capture") @NotBlank @Size(max = 64) String captureId,

        @Schema(description = "One-based immutable page") Integer page,
        @Schema(description = "Page size, at most 100") Integer size) {
    public PaymentCaptureLinesQuery {
        var normalized = PageQuery.normalized(page, size, PaymentResultCodeEnum.INVALID_ARGUMENT);
        page = normalized.page();
        size = normalized.size();
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
