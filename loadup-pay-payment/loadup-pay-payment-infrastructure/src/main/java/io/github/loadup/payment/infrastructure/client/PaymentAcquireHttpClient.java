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
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.contracts.event.payment.PaymentOutcomeEventDTO;
import io.github.loadup.contracts.payment.PaymentOutcomeAckDTO;
import io.github.loadup.payment.app.port.PaymentAcquireClient;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** HTTP implementation of the acquire client facade. */
@Component
public class PaymentAcquireHttpClient implements PaymentAcquireClient {
    private final AcquireHttpService acquireHttp;
    private final HttpTemplate http;

    public PaymentAcquireHttpClient(AcquireHttpService acquireHttp, HttpTemplate http) {
        this.acquireHttp = acquireHttp;
        this.http = http;
    }

    @Override
    public PaymentOutcomeAckDTO accept(EventEnvelope<PaymentOutcomeEventDTO> event, Duration budget) {
        return exchange(budget, () -> acquireHttp.paymentOutcome(event));
    }

    private <R> R exchange(Duration budget, Supplier<ServiceResult<R>> call) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        try {
            return ServiceInvoker.invoke(
                    () -> http.withDeadline(budget, call), RemoteErrorMapper.none(), DEPENDENCY_UNAVAILABLE);
        } catch (HttpCallException failure) {
            throw failure;
        } catch (RemoteBusinessException failure) {
            throw new CommonException(failure.getResultCode(), failure);
        } catch (CommonException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE, failure);
        }
    }
}
