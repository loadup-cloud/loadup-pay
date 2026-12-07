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
package io.github.loadup.payment.app.port;

import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentOutcomeEventDTO;
import io.github.loadup.contracts.event.payment.RefundMerchantEventDTO;
import io.github.loadup.contracts.payment.FeeRefundAckDTO;
import io.github.loadup.contracts.payment.PaymentOutcomeAckDTO;
import io.github.loadup.contracts.payment.RefundNotificationAckDTO;

/** Port for delivering payment outcomes and refund events to the acquire service. */
public interface PaymentAcquireClient {
    PaymentOutcomeAckDTO accept(EventEnvelope<PaymentOutcomeEventDTO> event);

    FeeRefundAckDTO acceptFeeRefund(EventEnvelope<OrderRefundSummaryEventDTO> event);

    RefundNotificationAckDTO acceptRefundNotification(EventEnvelope<RefundMerchantEventDTO> event);
}
