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
package io.github.loadup.acquire.infrastructure.client;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.PAYMENT_EXPIRED;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.PAYMENT_INPUT_EXPIRED;

import io.github.loadup.acquire.app.port.PaymentAcceptanceClient;
import io.github.loadup.acquire.app.port.PaymentAcceptanceRequest;
import io.github.loadup.acquire.app.port.PaymentClosureClient;
import io.github.loadup.acquire.app.port.PaymentOutcomeClient;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.components.http.HttpServiceResponses;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.contracts.payment.ParentFenceDTO;
import io.github.loadup.contracts.payment.PaymentCloseDTO;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentInputDTO;
import io.github.loadup.contracts.payment.PaymentInputExpiryDTO;
import io.github.loadup.contracts.payment.PaymentInputLookupDTO;
import io.github.loadup.contracts.payment.PaymentOutcomeDTO;
import io.github.loadup.contracts.payment.PaymentSettlementFactsDTO;
import io.github.loadup.payment.client.command.ParentPaymentFenceCommand;
import io.github.loadup.payment.client.command.PaymentCloseCommand;
import io.github.loadup.payment.client.command.PaymentExecuteCommand;
import io.github.loadup.payment.client.command.PaymentInputExpireCommand;
import io.github.loadup.payment.client.command.PaymentInputPrepareCommand;
import io.github.loadup.payment.client.http.PaymentHttpService;
import io.github.loadup.payment.client.query.ParentFenceStatusQuery;
import io.github.loadup.payment.client.query.PaymentInputLookupQuery;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** HTTP implementation of the payment acceptance client facade. */
@Component
public class PaymentAcceptanceHttpClient
        implements PaymentAcceptanceClient, PaymentOutcomeClient, PaymentClosureClient {
    private static final Duration PAYMENT_CALL_BUDGET = Duration.ofSeconds(8);
    private final PaymentHttpService paymentHttp;
    private final HttpTemplate http;

    public PaymentAcceptanceHttpClient(PaymentHttpService paymentHttp, HttpTemplate http) {
        this.paymentHttp = paymentHttp;
        this.http = http;
    }

    @Override
    public PaymentInputDTO prepareInput(PaymentInputPrepareCommand command) {
        return exchange(() -> paymentHttp.inputPrepare(command), true);
    }

    @Override
    public PaymentInputLookupDTO lookupInput(PaymentInputLookupQuery query) {
        return exchange(() -> paymentHttp.inputLookup(query), true);
    }

    @Override
    public PaymentInputExpiryDTO expireInput(PaymentInputExpireCommand command) {
        return exchange(() -> paymentHttp.inputExpire(command), true);
    }

    @Override
    public PaymentExecutionDTO accept(PaymentAcceptanceRequest request) {
        return exchange(() -> paymentHttp.accept(toCommand(request)), true);
    }

    @Override
    public PaymentExecutionDTO detail(String paymentId) {
        return exchange(() -> paymentHttp.detail(new IdQuery(paymentId)), false);
    }

    @Override
    public PaymentOutcomeDTO outcome(String paymentId) {
        return exchange(() -> paymentHttp.outcome(new IdQuery(paymentId)), false);
    }

    @Override
    public PaymentSettlementFactsDTO facts(String paymentId) {
        return exchange(() -> paymentHttp.facts(new IdQuery(paymentId)), false);
    }

    @Override
    public ParentFenceDTO fenceParent(ParentPaymentFenceCommand command) {
        return exchange(() -> paymentHttp.fenceParent(command), false);
    }

    @Override
    public PaymentCloseDTO close(PaymentCloseCommand command) {
        return exchange(() -> paymentHttp.close(command), false);
    }

    @Override
    public ParentFenceDTO parentFenceStatus(ParentFenceStatusQuery query) {
        return exchange(() -> paymentHttp.parentFenceStatus(query), false);
    }

    private static PaymentExecuteCommand toCommand(PaymentAcceptanceRequest request) {
        return new PaymentExecuteCommand(
                request.paymentId(),
                request.orderId(),
                request.allocationId(),
                request.admissionId(),
                request.payeeMerchantId(),
                request.amountMinor(),
                request.currency(),
                request.requestDigest(),
                request.choice(),
                request.preparedInputRef(),
                request.admittedTerms(),
                request.subject(),
                request.payableUntil());
    }

    private <R> R exchange(Supplier<SuccessResponse<R>> call, boolean guarded) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        try {
            return HttpServiceResponses.requiredData(http.withDeadline(PAYMENT_CALL_BUDGET, call));
        } catch (RuntimeException failure) {
            if (guarded) {
                var code = switch (HttpServiceResponses.resultCode(failure)) {
                    case "PAYMENT_IDEMPOTENCY_CONFLICT", "PAYMENT_INPUT_ALREADY_BOUND" -> IDEMPOTENCY_CONFLICT;
                    case "PAYMENT_EXPIRED" -> PAYMENT_EXPIRED;
                    case "PAYMENT_INPUT_EXPIRED" -> PAYMENT_INPUT_EXPIRED;
                    case "PAYMENT_INVALID_ARGUMENT" -> INVALID_ARGUMENT;
                    default -> DEPENDENCY_UNAVAILABLE;
                };
                throw new CommonException(code);
            }
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
    }
}
