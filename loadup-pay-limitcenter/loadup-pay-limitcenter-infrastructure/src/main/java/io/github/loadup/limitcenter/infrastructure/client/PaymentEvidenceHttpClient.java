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
package io.github.loadup.limitcenter.infrastructure.client;

import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.INVALID_STATE;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.components.http.HttpServiceResponses;
import io.github.loadup.limitcenter.app.model.payment.dto.PaymentSettlementFactsDTO;
import io.github.loadup.limitcenter.app.model.payment.dto.RefundSettlementFactsDTO;
import io.github.loadup.limitcenter.app.port.PaymentEvidenceClient;
import io.github.loadup.limitcenter.infrastructure.converter.RemoteContractConverter;
import io.github.loadup.payment.client.http.PaymentHttpService;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class PaymentEvidenceHttpClient implements PaymentEvidenceClient {
    private final RemoteContractConverter contracts;
    private final PaymentHttpService paymentHttp;

    public PaymentEvidenceHttpClient(PaymentHttpService paymentHttp, RemoteContractConverter contracts) {
        this.contracts = contracts;
        this.paymentHttp = paymentHttp;
    }

    @Override
    public PaymentSettlementFactsDTO paymentFacts(String paymentId) {
        return exchange(() -> contracts.fromPaymentPaymentSettlementFactsDTOSuccessResponse(
                paymentHttp.facts(new IdQuery(paymentId))));
    }

    @Override
    public RefundSettlementFactsDTO refundFacts(String refundId) {
        return exchange(() -> contracts.fromPaymentRefundSettlementFactsDTOSuccessResponse(
                paymentHttp.refundFacts(new IdQuery(refundId))));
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
