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
package io.github.loadup.contracts.payment;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;

/** Timing contract shared by admission, allocation and the channel adapters. */
public final class ChannelPaymentWindow {
    public static final long MIN_SUBMIT_SECONDS = 60;
    // Includes sub-second truncation and an initial scheduling allowance, not a delivery guarantee.
    public static final long MIN_WAIT_SECONDS = MIN_SUBMIT_SECONDS + 5;
    // Allow four full seconds for dispatch and preflight even after whole-second truncation.
    public static final long MIN_START_SECONDS = MIN_WAIT_SECONDS;
    private static final long ALIPAY_MAX_SECONDS = 15 * 86400L;

    private ChannelPaymentWindow() {}

    /** Bound only the new payment. Never extend the original order or a frozen payment. */
    public static LocalDateTime cap(PaymentBrand brand, LocalDateTime start, LocalDateTime deadline) {
        if (brand == PaymentBrand.ALIPAY && Duration.between(start, deadline).getSeconds() >= ALIPAY_MAX_SECONDS) {
            return start.plusSeconds(ALIPAY_MAX_SECONDS);
        }
        return deadline;
    }

    public static boolean tooLateToSubmit(Instant now, OffsetDateTime deadline) {
        return deadline.withNano(0).toInstant().isBefore(now.plusSeconds(MIN_SUBMIT_SECONDS));
    }

    /** Both providers send timestamps with whole-second precision. */
    public static boolean canSubmit(PaymentBrand brand, Instant now, OffsetDateTime deadline) {
        return !tooLateToSubmit(now, deadline)
                && (brand != PaymentBrand.ALIPAY
                        || Duration.between(now, deadline.withNano(0).toInstant())
                                        .getSeconds()
                                <= ALIPAY_MAX_SECONDS);
    }
}
