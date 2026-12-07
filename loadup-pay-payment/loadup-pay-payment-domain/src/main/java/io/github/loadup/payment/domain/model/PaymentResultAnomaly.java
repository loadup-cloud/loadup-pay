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

import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * A payment observation that could not be applied and needs operator review.
 *
 * @param id anomaly id
 * @param paymentId payment id
 * @param attemptId attempt id
 * @param receiptId receipt that observed the anomaly
 * @param reasonCode anomaly reason code
 * @param factsDigest digest of the observed facts
 * @param observationPayload raw observation payload
 * @param receivedAt receipt time in the business zone
 */
public record PaymentResultAnomaly(
        String id,
        String paymentId,
        String attemptId,
        String receiptId,
        String reasonCode,
        String factsDigest,
        @DiagnosticHidden String observationPayload,
        LocalDateTime receivedAt) {
    public PaymentResultAnomaly {
        DomainChecks.id(id);
        DomainChecks.id(paymentId);
        DomainChecks.id(attemptId);
        DomainChecks.id(receiptId);
        DomainChecks.text(reasonCode, 64);
        DomainChecks.text(factsDigest, 64);
        DomainChecks.text(observationPayload, 32768);
        Objects.requireNonNull(receivedAt);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
