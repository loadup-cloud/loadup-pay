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
package io.github.loadup.realtime.client.dto;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import java.time.OffsetDateTime;

/**
 * Trade detail combining the order projection and its independent refund summary.
 *
 * @param order order projection
 * @param refundSummary complete refund summary
 * @param snapshotAt snapshot time in the business zone
 */
public record TradeDetailDTO(
        @Schema(description = "Order") @Valid TradeOrderDTO order,

        @Schema(description = "Independent complete refund summary") @Valid OrderRefundSummaryEventDTO refundSummary,

        @Schema(description = "Snapshot at") OffsetDateTime snapshotAt) {
    public TradeDetailDTO {
        if (snapshotAt != null) {
            snapshotAt = snapshotAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
