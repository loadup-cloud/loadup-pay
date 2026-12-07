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

/** Outcome of checking whether a payment input has expired. */
public enum PaymentInputExpiryDisposition {
    /** Input is still usable. */
    INPUT_ACTIVE,
    /** A payment already exists for the input. */
    PAYMENT_EXISTS,
    /** Input expired and was closed. */
    EXPIRED_CLOSED
}
