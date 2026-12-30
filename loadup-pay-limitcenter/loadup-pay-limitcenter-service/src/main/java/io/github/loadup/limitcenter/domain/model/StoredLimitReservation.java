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
package io.github.loadup.limitcenter.domain.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.CONFLICT;
import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import java.util.Objects;

/**
 * Persisted limit reservation with its policy and request digests.
 *
 * @param reservation reservation state
 * @param policyHash policy content hash the reservation was made against
 * @param requestDigest digest of the original reservation request
 * @param callerServiceId service that requested the reservation
 */
public record StoredLimitReservation(
        LimitReservation reservation, String policyHash, String requestDigest, String callerServiceId) {
    public StoredLimitReservation {
        Objects.requireNonNull(reservation);
        DomainChecks.id(callerServiceId);
        require(
                policyHash != null
                        && policyHash.matches("[0-9a-f]{64}")
                        && requestDigest != null
                        && requestDigest.matches("[0-9a-f]{64}"),
                INVALID_ARGUMENT);
    }

    public StoredLimitReservation transitionTo(LimitReservation next) {
        require(reservation.id().equals(next.id()) && reservation.operationId().equals(next.operationId()), CONFLICT);
        reservation.requireSameIntent(
                next.paymentId(),
                next.orderId(),
                next.payeeMerchantId(),
                next.amount(),
                next.policyId(),
                next.policyVersion(),
                next.initiatedAt());
        return new StoredLimitReservation(next, policyHash, requestDigest, callerServiceId);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
