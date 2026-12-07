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
package io.github.loadup.payment.app.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import java.time.LocalDateTime;

/**
 * Page window over unknown recoveries ordered by first unknown time and record id.
 *
 * @param cutoff upper bound for the first unknown time; {@code null} means unbounded
 * @param afterFirstUnknownAt keyset cursor time; paired with {@code afterRecordId}
 * @param afterRecordId keyset cursor record id; paired with {@code afterFirstUnknownAt}
 * @param limit page size, from 1 to 100
 */
public record UnknownRecoveryWindow(
        LocalDateTime cutoff, LocalDateTime afterFirstUnknownAt, String afterRecordId, int limit) {
    public UnknownRecoveryWindow {
        require(
                limit >= 1 && limit <= 100 && (afterFirstUnknownAt == null) == (afterRecordId == null),
                INVALID_ARGUMENT);
        require(cutoff == null || cutoff.getNano() % 1000 == 0, INVALID_ARGUMENT);
        if (afterFirstUnknownAt != null) {
            DomainChecks.id(afterRecordId);
            require(
                    afterFirstUnknownAt.getNano() % 1000 == 0
                            && afterFirstUnknownAt.getYear() >= 1970
                            && afterFirstUnknownAt.getYear() <= 9998,
                    INVALID_ARGUMENT);
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
