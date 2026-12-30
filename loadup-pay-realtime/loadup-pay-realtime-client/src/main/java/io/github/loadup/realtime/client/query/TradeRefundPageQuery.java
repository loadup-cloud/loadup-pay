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
package io.github.loadup.realtime.client.query;

import io.github.loadup.commons.dto.PageQuery;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.realtime.client.error.RealtimeResultCodeEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

/**
 * Filtered page of projected trade refunds.
 *
 * @param payeeMerchantId optional payee merchant id filter
 * @param orderId order id filter
 * @param refundRequestId refund request id filter
 * @param state refund state filter
 * @param createdFrom creation lower bound in the business zone
 * @param createdTo creation upper bound in the business zone
 * @param page one-based page number
 * @param size page size, at most 100
 */
public record TradeRefundPageQuery(
        @Schema(description = "Optional payee merchant id filter") @Size(max = 64) String payeeMerchantId,

        @Schema(description = "Order id") @Size(max = 64) String orderId,

        @Schema(description = "Refund request id") @Size(max = 64) String refundRequestId,

        @Schema(description = "State") RefundState state,
        @Schema(description = "Created from") OffsetDateTime createdFrom,
        @Schema(description = "Created to") OffsetDateTime createdTo,
        @Schema(description = "Page") Integer page,
        @Schema(description = "Size") Integer size,

        @Schema(description = "Exact store ID") @Size(max = 64) String storeId,

        @Schema(description = "Merchant name, code or ID") @Size(max = 200) String merchantKeyword,

        @Schema(description = "Store name, code or ID") @Size(max = 128) String storeKeyword) {
    public TradeRefundPageQuery {
        if (storeId != null) DomainChecks.id(storeId);
        if (payeeMerchantId != null) {
            DomainChecks.id(payeeMerchantId);
        }
        createdFrom = BusinessTime.normalize(createdFrom);
        createdTo = BusinessTime.normalize(createdTo);
        var bounds = PageQuery.normalized(page, size, RealtimeResultCodeEnum.INVALID_PAGE);
        page = bounds.page();
        size = bounds.size();
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
