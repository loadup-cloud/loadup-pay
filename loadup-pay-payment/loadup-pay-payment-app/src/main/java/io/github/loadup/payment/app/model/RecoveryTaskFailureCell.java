/*
 * Copyright (C) 2026 LoadUp Cloud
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
import java.time.LocalDateTime;
import java.util.Objects;

/** Exhausted recovery task backlog; count is not a financial outcome. */
public record RecoveryTaskFailureCell(Kind kind, long failedCount, LocalDateTime oldestFailedAt) {
    public RecoveryTaskFailureCell {
        Objects.requireNonNull(kind);
        require(
                failedCount >= 0 && (failedCount == 0 ? oldestFailedAt == null : oldestFailedAt != null),
                INVALID_ARGUMENT);
    }

    public static RecoveryTaskFailureCell empty(Kind kind) {
        return new RecoveryTaskFailureCell(kind, 0L, null);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }

    public enum Kind {
        COLLECTION,
        REFUND,
        DELIVERY,
        INTEGRITY
    }
}
