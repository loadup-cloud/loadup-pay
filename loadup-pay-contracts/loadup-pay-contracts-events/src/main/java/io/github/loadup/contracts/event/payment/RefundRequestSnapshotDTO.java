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

import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.event.FrozenEventTypes;
import io.github.loadup.contracts.payment.PaymentAmounts;
import java.time.OffsetDateTime;
import java.util.Set;

/** Acquire-owned merchant refund snapshot. */
public record RefundRequestSnapshotDTO(
        String refundRequestId,
        String orderId,
        String payeeMerchantId,
        String merchantRefundNo,
        long amountMinor,
        String currency,
        String state,
        long succeededMinor,
        long failedMinor,
        int unknownCount,
        OffsetDateTime refundCreatedAt,
        long sourceVersion) {

    public static final String TYPE = "pay.acquire.refund-request-snapshot.v1";
    private static final Set<String> STATES = Set.of("INIT", "PROCESSING", "SUCCEEDED", "PARTIAL_SUCCEEDED", "FAILED");

    public RefundRequestSnapshotDTO {
        DomainChecks.id(refundRequestId);
        DomainChecks.id(orderId);
        DomainChecks.id(payeeMerchantId);
        DomainChecks.text(merchantRefundNo, 64);
        PaymentAmounts.cnyAmount(amountMinor, currency);
        require(
                amountMinor > 0
                        && succeededMinor >= 0
                        && succeededMinor <= amountMinor
                        && failedMinor >= 0
                        && failedMinor <= amountMinor - succeededMinor
                        && unknownCount >= 0
                        && sourceVersion >= 0
                        && state != null
                        && STATES.contains(state)
                        && refundCreatedAt != null,
                INVALID_ARGUMENT);
        refundCreatedAt = refundCreatedAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
    }

    public void requireEnvelope(EventEnvelope<?> envelope) {
        require(equals(envelope.data()), INVALID_ARGUMENT);
        FrozenEventTypes.requireSource(envelope, TYPE, "acquire", refundRequestId, sourceVersion);
    }
}
