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
package io.github.loadup.payment.domain.gateway;

import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.payment.execution.model.ChannelNotificationAcknowledgement;
import io.github.loadup.payment.execution.model.ChannelNotificationHint;
import io.github.loadup.payment.execution.model.ChannelNotificationInput;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.ChannelRefundNotificationHint;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import io.github.loadup.payment.execution.model.VerifiedChannelNotification;
import io.github.loadup.payment.execution.model.VerifiedChannelRefundNotification;

/** Port for receiving and normalizing channel payment notifications. */
public interface PaymentChannelNotificationGateway {
    ChannelNotificationHint identify(PaymentBrand channel, String bindingRevisionId, ChannelNotificationInput input);

    VerifiedChannelNotification verify(ChannelPaymentTarget target, ChannelNotificationInput input);

    ChannelRefundNotificationHint identifyRefund(
            PaymentBrand channel, String bindingRevisionId, ChannelNotificationInput input);

    VerifiedChannelRefundNotification verifyRefund(PreparedChannelRefund target, ChannelNotificationInput input);

    ChannelNotificationAcknowledgement acknowledgement(PaymentBrand channel, boolean accepted);
}
