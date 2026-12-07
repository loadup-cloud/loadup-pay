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

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.payment.execution.model.RefundObservation;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Durable record of one refund observation received from a channel or query.
 *
 * @param id receipt id
 * @param refundId refund id
 * @param source observation source
 * @param receiptKey channel receipt key
 * @param factsDigest digest of the observed facts
 * @param sourceDigest digest of the raw source payload
 * @param observationPayload raw observation payload
 * @param disposition how the observation was applied
 * @param reasonCode reason code when ignored or conflicting
 * @param receivedAt receipt time in the business zone
 */
public record RefundChannelReceipt(
        String id,
        String refundId,
        RefundObservation.Source source,
        String receiptKey,
        String factsDigest,
        String sourceDigest,
        @DiagnosticHidden String observationPayload,
        RefundReceiptDisposition disposition,
        String reasonCode,
        LocalDateTime receivedAt) {
    public RefundChannelReceipt {
        DomainChecks.id(id);
        DomainChecks.id(refundId);
        Objects.requireNonNull(source);
        DomainChecks.text(receiptKey, 128);
        DomainChecks.text(observationPayload, 32768);
        Objects.requireNonNull(receivedAt);
        Objects.requireNonNull(disposition);
        require(
                factsDigest != null
                        && factsDigest.matches("[0-9a-f]{64}")
                        && sourceDigest != null
                        && sourceDigest.matches("[0-9a-f]{64}"),
                INVALID_ARGUMENT);
        if (reasonCode != null) {
            DomainChecks.text(reasonCode, 64);
        }
        require(disposition != RefundReceiptDisposition.CONFLICT || reasonCode != null, INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
