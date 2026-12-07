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
import java.time.OffsetDateTime;

/**
 * Public business projection; source evidence ids, channel accounts and submission secrets are
 * excluded.
 */
/**
 * Merchant notification body describing a refund on an order.
 *
 * @param orderId order id
 * @param refundRequestId refund request id
 * @param merchantRefundNo merchant-assigned refund number
 * @param refundId refund id
 * @param paymentId payment id the refund belongs to
 * @param payeeMerchantId payee merchant id
 * @param amountMinor refund amount in minor units
 * @param currency ISO 4217 currency code
 * @param state refund state
 * @param succeededMinor refunded amount that succeeded in minor units
 * @param failedMinor refunded amount that failed in minor units
 * @param succeededAt time the refund succeeded, when applicable
 */
public record MerchantRefundNotificationData(
        String orderId,
        String refundRequestId,
        String merchantRefundNo,
        String refundId,
        String paymentId,
        String payeeMerchantId,
        long amountMinor,
        String currency,
        String state,
        long succeededMinor,
        long failedMinor,
        OffsetDateTime succeededAt) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
