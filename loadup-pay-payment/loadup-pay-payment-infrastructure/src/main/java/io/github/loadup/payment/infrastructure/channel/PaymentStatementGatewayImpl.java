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
package io.github.loadup.payment.infrastructure.channel;

import io.github.loadup.payment.channel.api.facade.ChannelStatementFacade;
import io.github.loadup.payment.domain.gateway.PaymentStatementGateway;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelStatementRequest;
import io.github.loadup.payment.execution.model.VerifiedChannelStatement;
import org.springframework.stereotype.Component;

/** Channel-backed implementation of the payment statement gateway. */
@Component
public class PaymentStatementGatewayImpl implements PaymentStatementGateway {
    private final ChannelStatementFacade channels;

    public PaymentStatementGatewayImpl(ChannelStatementFacade channels) {
        this.channels = channels;
    }

    @Override
    public VerifiedChannelStatement download(ChannelBindingRevision binding, ChannelStatementRequest request) {
        return channels.download(new ChannelExecutionContext(binding), request);
    }
}
