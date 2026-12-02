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

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.components.http.HttpServiceResponses;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.RefundSnapshotEventDTO;
import io.github.loadup.payment.app.model.realtime.dto.ProjectionAckDTO;
import io.github.loadup.payment.app.port.PaymentRealtimeClient;
import io.github.loadup.payment.infrastructure.converter.RemoteContractConverter;
import io.github.loadup.realtime.client.http.RealtimeHttpService;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class PaymentRealtimeHttpClient implements PaymentRealtimeClient {
    private final RemoteContractConverter contracts;
    private final RealtimeHttpService realtimeHttp;

    public PaymentRealtimeHttpClient(RealtimeHttpService realtimeHttp, RemoteContractConverter contracts) {
        this.contracts = contracts;
        this.realtimeHttp = realtimeHttp;
    }

    @Override
    public ProjectionAckDTO apply(EventEnvelope<PaymentSnapshotEventDTO> event) {
        return exchange(() -> contracts.fromRealtimeProjectionAckDTOSuccessResponse(realtimeHttp.payment(event)));
    }

    @Override
    public ProjectionAckDTO applyRefund(EventEnvelope<RefundSnapshotEventDTO> event) {
        return exchange(() -> contracts.fromRealtimeProjectionAckDTOSuccessResponse(realtimeHttp.refund(event)));
    }

    @Override
    public ProjectionAckDTO applyRefundSummary(EventEnvelope<OrderRefundSummaryEventDTO> event) {
        return exchange(() -> contracts.fromRealtimeProjectionAckDTOSuccessResponse(realtimeHttp.refundSummary(event)));
    }

    private ProjectionAckDTO exchange(Supplier<SuccessResponse<ProjectionAckDTO>> call) {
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
