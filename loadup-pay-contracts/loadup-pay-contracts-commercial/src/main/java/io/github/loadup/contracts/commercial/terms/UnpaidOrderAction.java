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
package io.github.loadup.contracts.commercial.terms;

/** Action taken when an order reaches its payment deadline unpaid. */
public enum UnpaidOrderAction {
    /** Close the order. */
    CLOSE,
    /** Leave the order pending for later payment. */
    KEEP_PENDING;

    /** A full refund needs time after the latest possible collection, even with all extensions. */
    public boolean collectionEndsBeforeRefundExpiry(long maxWaitSeconds, long extensionMaxSeconds, long windowSeconds) {
        // Compare by subtraction to avoid overflowing the sum of two positive durations.
        return this == CLOSE
                && maxWaitSeconds > 0
                && extensionMaxSeconds >= 0
                && windowSeconds > maxWaitSeconds
                && extensionMaxSeconds < windowSeconds - maxWaitSeconds;
    }
}
