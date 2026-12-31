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
package io.github.loadup.payment.channel.api.facade;

import io.github.loadup.commons.log.annotation.ServiceDigest;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentRequest;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.PaymentObservation;
import java.util.function.Consumer;

/** Unified channel entry point; routes the requested channel to its registered strategy. */
@ServiceDigest(component = "channel")
public interface ChannelPaymentFacade extends ChannelPaymentOperations {
    @Override
    @ServiceDigest(request = {"p1.payment.identity.paymentId", "p1.payment.identity.channel"})
    ChannelPaymentSubmission submit(ChannelExecutionContext context, ChannelPaymentRequest request);

    @Override
    @ServiceDigest(request = {"p1.identity.paymentId", "p1.identity.channel"})
    ChannelPaymentSubmission recover(ChannelExecutionContext context, ChannelPaymentRecovery request);

    @Override
    @ServiceDigest(
            request = {"p1.identity.paymentId", "p1.identity.channel"},
            response = {"kind"})
    PaymentObservation query(ChannelExecutionContext context, ChannelPaymentTarget target);

    @Override
    @ServiceDigest(
            request = {"p1.identity.paymentId", "p1.identity.channel"},
            response = {"kind"})
    PaymentObservation close(
            ChannelExecutionContext context, ChannelPaymentTarget target, Consumer<PaymentObservation> beforeClose);
}
