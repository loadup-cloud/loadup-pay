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
package io.github.loadup.productcenter.infrastructure.client;

import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.INVALID_STATE;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivateCommand;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivationDTO;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.productcenter.app.port.PolicyActivationClient;
import java.time.Duration;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Outbound client that activates limit policies in the limit center. */
@Component
public class LimitPolicyActivationHttpClient implements PolicyActivationClient {
    private final LimitCenterHttpService limitCenterHttp;
    private final HttpTemplate http;

    public LimitPolicyActivationHttpClient(LimitCenterHttpService limitCenterHttp, HttpTemplate http) {
        this.limitCenterHttp = limitCenterHttp;
        this.http = http;
    }

    @Override
    public LimitPolicyActivationDTO activate(LimitPolicyActivateCommand command, Duration budget) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        try {
            return ServiceInvoker.invoke(
                    () -> http.withDeadline(budget, () -> limitCenterHttp.activate(command)),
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
