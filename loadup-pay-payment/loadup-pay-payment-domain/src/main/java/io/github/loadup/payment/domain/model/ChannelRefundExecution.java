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
package io.github.loadup.payment.domain.model;

import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import java.time.LocalDateTime;

/** Payment's channel execution, bound to an allocation issued by Acquire. */
public record ChannelRefundExecution(
        String allocationId,
        String orderId,
        String payeeMerchantId,
        RefundOrder refund,
        PreparedChannelRefund prepared,
        LocalDateTime createdAt,
        LocalDateTime originalSucceededAt,
        LocalDateTime submissionStartedAt,
        String channelRefundTransactionNo,
        LocalDateTime succeededAt) {

    public ChannelRefundExecutionDTO snapshot() {
        return snapshot(refund, succeededAt);
    }

    public ChannelRefundExecutionDTO snapshot(RefundOrder current, LocalDateTime successTime) {
        return new ChannelRefundExecutionDTO(
                current.id(),
                allocationId,
                current.refundRequestId(),
                orderId,
                current.paymentId(),
                payeeMerchantId(),
                current.amount().getCent(),
                current.amount().getCurrencyValue(),
                current.state(),
                current.version(),
                current.terminalEvidenceId(),
                successTime == null ? null : BusinessTime.external(successTime));
    }
}
