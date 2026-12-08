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
package io.github.loadup.realtime.domain.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentAmounts;
import java.time.LocalDateTime;

/** Projected acquire-owned refund request. */
public record TradeRefundRequestProjection(
        String refundRequestId,
        String orderId,
        String payeeMerchantId,
        String merchantRefundNo,
        Money amount,
        String state,
        long succeededMinor,
        long failedMinor,
        int unknownCount,
        LocalDateTime refundCreatedAt,
        SourceVersion source,
        LocalDateTime snapshotAt) {
    public TradeRefundRequestProjection {
        DomainChecks.id(refundRequestId);
        DomainChecks.id(orderId);
        DomainChecks.id(payeeMerchantId);
        DomainChecks.text(merchantRefundNo, 64);
        PaymentAmounts.cnyAmount(amount);
        require(
                amount.getCent() > 0
                        && succeededMinor >= 0
                        && succeededMinor <= amount.getCent()
                        && failedMinor >= 0
                        && failedMinor <= amount.getCent() - succeededMinor
                        && unknownCount >= 0,
                INVALID_ARGUMENT);
        require(refundCreatedAt != null && snapshotAt != null && source != null, INVALID_ARGUMENT);
        require(
                refundRequestId.equals(source.aggregateId())
                        && "acquire".equals(source.producer())
                        && "RefundRequest".equals(source.aggregateType()),
                INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
