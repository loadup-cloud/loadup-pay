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
package io.github.loadup.payment.infrastructure.client;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;

import io.github.loadup.acquire.client.http.AcquireHttpService;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.components.http.HttpServiceResponses;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentOutcomeEventDTO;
import io.github.loadup.contracts.event.payment.RefundMerchantEventDTO;
import io.github.loadup.payment.app.model.acquire.dto.FeeRefundAckDTO;
import io.github.loadup.payment.app.model.acquire.dto.PaymentOutcomeAckDTO;
import io.github.loadup.payment.app.model.acquire.dto.RefundNotificationAckDTO;
import io.github.loadup.payment.app.port.PaymentAcquireClient;
import io.github.loadup.payment.infrastructure.converter.RemoteContractConverter;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class PaymentAcquireHttpClient implements PaymentAcquireClient {
    private final RemoteContractConverter contracts;
    private final AcquireHttpService acquireHttp;

    public PaymentAcquireHttpClient(AcquireHttpService acquireHttp, RemoteContractConverter contracts) {
        this.contracts = contracts;
        this.acquireHttp = acquireHttp;
    }

    @Override
    public PaymentOutcomeAckDTO accept(EventEnvelope<PaymentOutcomeEventDTO> event) {
        return exchange(
                () -> contracts.fromAcquirePaymentOutcomeAckDTOSuccessResponse(acquireHttp.paymentOutcome(event)));
    }

    @Override
    public FeeRefundAckDTO acceptFeeRefund(EventEnvelope<OrderRefundSummaryEventDTO> event) {
        return exchange(() -> contracts.fromAcquireFeeRefundAckDTOSuccessResponse(acquireHttp.feeRefund(event)));
    }

    @Override
    public RefundNotificationAckDTO acceptRefundNotification(EventEnvelope<RefundMerchantEventDTO> event) {
        return exchange(() ->
                contracts.fromAcquireRefundNotificationAckDTOSuccessResponse(acquireHttp.refundNotification(event)));
    }

    private <R> R exchange(Supplier<SuccessResponse<R>> call) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        try {
            return HttpServiceResponses.requiredData(call.get());
        } catch (RuntimeException failure) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
    }
}
