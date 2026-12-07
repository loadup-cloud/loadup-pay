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
package io.github.loadup.payment.client.dto;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.contracts.event.payment.RefundState;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/**
 * One payment's share of a refund request.
 *
 * @param sequenceNo allocation sequence within the plan
 * @param paymentId payment id
 * @param refundId refund id created for this allocation
 * @param amountMinor allocated amount in CNY minor units
 * @param state refund state of the allocated refund
 */
public record RefundAllocationDTO(
        @Schema(description = "Sequence no") int sequenceNo,
        @Schema(description = "Payment id") @Size(max = 64) String paymentId,
        @Schema(description = "Refund id") @Size(max = 64) String refundId,
        @Schema(description = "Amount minor") long amountMinor,
        @Schema(description = "State") RefundState state) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
