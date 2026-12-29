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

/** Action the cashier must perform to continue a payment. */
public enum PaymentActionType {
    /** No further action is required. */
    NONE,
    /** Wait for an asynchronous result. */
    WAIT,
    /** Redirect the payer to an external page. */
    REDIRECT,
    /** Render the authenticated QR payload locally. */
    DISPLAY_QR,
    /** POST signed fields to a fixed payment gateway. */
    FORM_POST,
    /** Invoke the channel's JavaScript bridge. */
    INVOKE_JSAPI
}
