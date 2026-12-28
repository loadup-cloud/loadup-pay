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
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;

import io.github.loadup.acquire.app.port.OrderAdmissionClient;
import io.github.loadup.acquire.infrastructure.security.DelegatedCredentialResolver;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionDTO;
import io.github.loadup.productcenter.client.command.OrderAdmissionAuthorizeCommand;
import io.github.loadup.productcenter.client.http.ProductHttpService;
import java.time.Duration;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** HTTP implementation of the order admission client facade. */
@Component
public class OrderAdmissionHttpClient implements OrderAdmissionClient {
    private static final Duration ADMISSION_CALL_BUDGET = Duration.ofSeconds(6);
    private final DelegatedCredentialResolver credentials;
    private final ProductHttpService productHttp;
    private final HttpTemplate http;

    public OrderAdmissionHttpClient(
            ProductHttpService productHttp, DelegatedCredentialResolver credentials, HttpTemplate http) {
        this.productHttp = productHttp;
        this.credentials = credentials;
        this.http = http;
    }

    @Override
    public OrderAdmissionDTO authorize(OrderAdmissionAuthorizeCommand command) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        String token = credentials.resolve();
        try {
            return ServiceInvoker.invoke(
                    () -> http.withDeadline(
                            ADMISSION_CALL_BUDGET, () -> productHttp.authorize("Bearer " + token, command)),
                    RemoteErrorMapper.none(),
                    DEPENDENCY_UNAVAILABLE);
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
