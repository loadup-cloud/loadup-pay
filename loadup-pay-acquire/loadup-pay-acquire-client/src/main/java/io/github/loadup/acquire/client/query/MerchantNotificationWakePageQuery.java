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
package io.github.loadup.acquire.client.query;

import io.github.loadup.acquire.client.error.AcquireResultCodeEnum;
import io.github.loadup.commons.dto.PageQuery;
import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Pages the wake-up audit records of one merchant notification delivery.
 *
 * @param deliveryId original notification delivery id
 * @param page one-based page number
 * @param size page size, at most 100
 */
public record MerchantNotificationWakePageQuery(
        @Schema(description = "Original notification delivery id") @NotBlank @Size(max = 64) String deliveryId,

        @Schema(description = "Page number starting at 1") Integer page,
        @Schema(description = "Page size, up to 100") Integer size) {
    public MerchantNotificationWakePageQuery {
        var bounds = PageQuery.normalized(page, size, AcquireResultCodeEnum.INVALID_PAGE);
        page = bounds.page();
        size = bounds.size();
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
