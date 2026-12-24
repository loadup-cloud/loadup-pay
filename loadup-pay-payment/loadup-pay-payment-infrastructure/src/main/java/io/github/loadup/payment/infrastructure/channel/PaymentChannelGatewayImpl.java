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
package io.github.loadup.payment.infrastructure.channel;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.CHANNEL_BINDING_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.payment.app.service.PaymentChannelRequestFactory;
import io.github.loadup.payment.channel.api.facade.ChannelPaymentFacade;
import io.github.loadup.payment.domain.gateway.ChannelBindingGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.execution.error.ChannelSubmissionRejected;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentRequest;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.ChannelPaymentValidation;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.PreparedChannelPayment;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import io.github.loadup.payment.execution.model.RefundObservation;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Bridges payment-owned persistence to the independent channel facade; contains no channel
 * protocol.
 */
@Component
public class PaymentChannelGatewayImpl implements PaymentChannelGateway {
    private final ChannelPaymentFacade channels;
    private final ChannelBindingGateway bindings;
    private final PaymentChannelRequestFactory requests;

    public PaymentChannelGatewayImpl(
            ChannelPaymentFacade channels, ChannelBindingGateway bindings, PaymentChannelRequestFactory requests) {
        this.channels = channels;
        this.bindings = bindings;
        this.requests = requests;
    }

    @Override
    public void validate(ChannelPaymentValidation request) {
        channels.validate(context(request.identity()), request);
    }

    @Override
    public ChannelPaymentSubmission submit(PreparedChannelPayment payment) {
        final ChannelExecutionContext context;
        final ChannelPaymentRequest request;
        try {
            context = context(payment.identity());
            request = requests.create(payment);
        } catch (CommonException local) {
            throw new ChannelSubmissionRejected(local);
        }
        // Transport failures do not prove absence, even when they use the same result code.
        return channels.submit(context, request);
    }

    @Override
    public ChannelPaymentSubmission restoreAlipayH5Action(PreparedChannelPayment payment) {
        return channels.submit(context(payment.identity()), requests.createLocalAlipayH5(payment));
    }

    @Override
    public PaymentObservation query(ChannelPaymentTarget target) {
        return channels.query(context(target.identity()), target);
    }

    @Override
    public ChannelPaymentSubmission recover(ChannelPaymentRecovery request) {
        return channels.recover(context(request.identity()), request);
    }

    @Override
    public PaymentObservation close(ChannelPaymentTarget target, Consumer<PaymentObservation> beforeClose) {
        return channels.close(context(target.identity()), target, beforeClose);
    }

    @Override
    public boolean canRefund(PreparedChannelRefund refund) {
        // This path is called while refund locks are held; never read bindings or credentials here.
        return channels.canRefund(refund);
    }

    @Override
    public RefundObservation submitRefund(PreparedChannelRefund refund) {
        return channels.submitRefund(context(refund.original()), refund);
    }

    @Override
    public RefundObservation recoverRefund(PreparedChannelRefund refund) {
        return channels.recoverRefund(context(refund.original()), refund);
    }

    @Override
    public RefundObservation queryRefund(PreparedChannelRefund refund) {
        return channels.queryRefund(context(refund.original()), refund);
    }

    private ChannelExecutionContext context(ChannelPaymentIdentity identity) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        var binding = bindings.findRevision(identity.bindingRevisionId())
                .orElseThrow(() -> new CommonException(CHANNEL_BINDING_UNAVAILABLE));
        return new ChannelExecutionContext(binding);
    }
}
