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
package io.github.loadup.payment.app.service;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.NOT_FOUND;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.PAYMENT_EXPIRED;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.NoInteractionDTO;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.app.converter.PaymentChannelInputConverter;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentAttemptGateway;
import io.github.loadup.payment.execution.model.ChannelPaymentRequest;
import io.github.loadup.payment.execution.model.PreparedChannelPayment;
import java.time.Clock;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Resolves only the original winner's submitted attempt and bound input; never an HTTP entry point.
 */
@Component
public class PaymentChannelRequestFactory {
    private final PaymentAcceptanceGateway payments;
    private final PaymentAttemptGateway attempts;
    private final PaymentAcceptanceCodec codec;
    private final PaymentInputAccess inputs;
    private final PaymentChannelInputConverter converter;
    private final PaymentAcceptanceTransactions transactions;
    private final Clock clock;

    public PaymentChannelRequestFactory(
            PaymentAcceptanceGateway payments,
            PaymentAttemptGateway attempts,
            PaymentAcceptanceCodec codec,
            PaymentInputAccess inputs,
            PaymentChannelInputConverter converter,
            PaymentAcceptanceTransactions transactions,
            Clock clock) {
        this.payments = payments;
        this.attempts = attempts;
        this.codec = codec;
        this.inputs = inputs;
        this.converter = converter;
        this.transactions = transactions;
        this.clock = clock;
    }

    public ChannelPaymentRequest create(PreparedChannelPayment prepared) {
        return create(prepared, false);
    }

    public ChannelPaymentRequest createLocalAlipayH5(PreparedChannelPayment prepared) {
        if (prepared == null
                || prepared.identity().channel() != PaymentBrand.ALIPAY
                || prepared.method() != PaymentMethod.H5) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return create(prepared, true);
    }

    private ChannelPaymentRequest create(PreparedChannelPayment prepared, boolean localH5) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        if (prepared == null) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return transactions.guarded(() -> {
            var accepted =
                    payments.find(prepared.identity().paymentId()).orElseThrow(() -> new CommonException(NOT_FOUND));
            var stored =
                    attempts.find(prepared.identity().attemptId()).orElseThrow(() -> new CommonException(NOT_FOUND));
            var binding = localH5
                    ? PaymentExecutionBindings.observable(accepted, stored).requireActive()
                    : PaymentExecutionBindings.submissionRequest(accepted, stored);
            var attempt = stored.attempt();
            // Direct Alipay WAP signs locally from the frozen trade; no warmed payer input is used.
            if (localH5 && attempt.binding().accessMode() != AccessMode.DIRECT) {
                throw new CommonException(INVALID_ARGUMENT);
            }
            if (!attempt.identity().equals(prepared.identity())
                    || !attempt.amount().equals(prepared.amount())
                    || attempt.method() != prepared.method()
                    || attempt.executionEpoch() != prepared.executionEpoch()
                    || !Objects.equals(stored.preparedInputRef(), prepared.preparedInputRef())) {
                throw new CommonException(INVALID_STATE);
            }
            var original = codec.decode(accepted);
            PaymentExecutionBindings.route(
                    binding, original.choice().channel(), original.choice().method(), original.preparedInputRef());
            if (!clock.instant().isBefore(original.payableUntil().toInstant())) {
                throw new CommonException(PAYMENT_EXPIRED);
            }
            var input = localH5
                    ? new NoInteractionDTO()
                    : inputs.openForAttempt(
                            prepared.identity().paymentId(), prepared.identity().attemptId());
            return converter.toRequest(prepared, original, converter.toInput(input));
        });
    }
}
