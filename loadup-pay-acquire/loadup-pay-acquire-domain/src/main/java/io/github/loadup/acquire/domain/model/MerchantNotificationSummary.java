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
package io.github.loadup.acquire.domain.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.acquire.client.enums.MerchantNotificationState;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import java.time.LocalDateTime;
import java.util.Objects;

/** Read-only list projection without the frozen body or delivery configuration. */
public record MerchantNotificationSummary(
        String id,
        String eventId,
        String orderId,
        String payeeMerchantId,
        String eventType,
        String aggregateId,
        long sourceVersion,
        MerchantNotificationState state,
        int attemptCount,
        int maxAttempts,
        LocalDateTime occurredAt,
        LocalDateTime expiresAt,
        LocalDateTime nextAttemptAt,
        LocalDateTime acknowledgedAt,
        long rowVersion) {
    public MerchantNotificationSummary {
        DomainChecks.id(id);
        DomainChecks.id(eventId);
        DomainChecks.id(orderId);
        DomainChecks.id(payeeMerchantId);
        DomainChecks.id(aggregateId);
        DomainChecks.text(eventType, 64);
        Objects.requireNonNull(state);
        require(
                sourceVersion > 0
                        && rowVersion >= 0
                        && maxAttempts > 0
                        && attemptCount >= 0
                        && attemptCount <= maxAttempts,
                INVALID_ARGUMENT);
        require(state != MerchantNotificationState.INIT || attemptCount == 0, INVALID_ARGUMENT);
        require((state == MerchantNotificationState.ACKED) == (acknowledgedAt != null), INVALID_ARGUMENT);
        require(
                expiresAt.isAfter(occurredAt)
                        && !nextAttemptAt.isBefore(occurredAt)
                        && !nextAttemptAt.isAfter(expiresAt),
                INVALID_ARGUMENT);
        require(
                acknowledgedAt == null || !acknowledgedAt.isBefore(occurredAt) && acknowledgedAt.isBefore(expiresAt),
                INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
