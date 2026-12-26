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
package io.github.loadup.acquire.client.enums;

/** Only acquiring-owned native task types may be inspected or retried. */
public enum AcquireRecoveryKind {
    PAYMENT_ALLOCATION,
    ORDER_DEADLINE,
    ORDER_CLOSURE,
    ORDER_PROJECTION,
    REFUND_DISPATCH,
    REFUND_LIMIT_RESTORE,
    REFUND_PROJECTION;

    public boolean byNativeTaskId() {
        return this == ORDER_PROJECTION || refundTask();
    }

    public boolean refundTask() {
        return this == REFUND_DISPATCH || this == REFUND_LIMIT_RESTORE || this == REFUND_PROJECTION;
    }
}
