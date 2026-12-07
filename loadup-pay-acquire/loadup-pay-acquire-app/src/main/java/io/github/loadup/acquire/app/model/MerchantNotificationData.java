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
package io.github.loadup.acquire.app.model;

import io.github.loadup.commons.json.ToStringAsJson;

/**
 * Explicit merchant projection; no channel credentials, buyer identity or internal evidence tokens.
 */
/**
 * Merchant notification body describing an order payment.
 *
 * @param orderId order id
 * @param paymentId payment id
 * @param payeeMerchantId payee merchant id
 * @param amountMinor paid amount in minor units
 * @param currency ISO 4217 currency code
 * @param orderPaidAmountMinor total paid amount of the order in minor units
 * @param orderAmountMinor total payable amount of the order in minor units
 * @param orderState order state after the payment
 */
public record MerchantNotificationData(
        String orderId,
        String paymentId,
        String payeeMerchantId,
        long amountMinor,
        String currency,
        long orderPaidAmountMinor,
        long orderAmountMinor,
        String orderState) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
