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
package io.github.loadup.contracts.event.payment;

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentAmounts;
import java.time.OffsetDateTime;
import java.util.Objects;

/** A Payment-owned channel observation of one Acquire refund allocation. */
public record ChannelRefundExecutionDTO(
        String executionId,
        String refundAllocationId,
        String refundRequestId,
        String orderId,
        String paymentId,
        String payeeMerchantId,
        long amountMinor,
        String currency,
        RefundState state,
        long version,
        String evidenceId,
        OffsetDateTime succeededAt) {

    public ChannelRefundExecutionDTO {
        DomainChecks.id(executionId);
        DomainChecks.id(refundAllocationId);
        DomainChecks.id(refundRequestId);
        DomainChecks.id(orderId);
        DomainChecks.id(paymentId);
        DomainChecks.id(payeeMerchantId);
        PaymentAmounts.cnyAmount(amountMinor, currency);
        require(amountMinor > 0 && version >= 0, INVALID_ARGUMENT);
        Objects.requireNonNull(state);
        if (state == RefundState.SUCCEEDED || state == RefundState.FAILED) {
            DomainChecks.id(evidenceId);
            require(version > 0, INVALID_ARGUMENT);
        } else {
            require(evidenceId == null, INVALID_ARGUMENT);
        }
        require((state == RefundState.SUCCEEDED) == (succeededAt != null), INVALID_ARGUMENT);
        if (succeededAt != null) {
            succeededAt = succeededAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
    }
}
