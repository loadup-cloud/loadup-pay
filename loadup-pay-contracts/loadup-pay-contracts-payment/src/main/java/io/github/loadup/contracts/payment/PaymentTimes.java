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
package io.github.loadup.contracts.payment;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;

/** Comparison rules for timestamps reported by payment channels. */
public final class PaymentTimes {
    private PaymentTimes() {}

    public static boolean successWithinAcceptance(OffsetDateTime initiatedAt, OffsetDateTime succeededAt) {
        // Channel results may only carry whole seconds. Keep the original timestamps in storage and events.
        var earliest = succeededAt.getNano() == 0 ? initiatedAt.truncatedTo(ChronoUnit.SECONDS) : initiatedAt;
        return !succeededAt.isBefore(earliest);
    }
}
