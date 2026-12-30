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
package io.github.loadup.merchantcenter.contract.infrastructure.client;

import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.INVALID_STATE;

import io.github.loadup.components.database.TransactionGuard;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivateCommand;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivationDTO;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.merchantcenter.contract.app.port.PolicyActivationClient;
import java.time.Duration;
import org.springframework.stereotype.Component;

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
        TransactionGuard.requireAbsent(INVALID_STATE);
        return ServiceInvoker.invokeLocal(
                () -> http.withDeadline(budget, () -> limitCenterHttp.activate(command)),
                RemoteErrorMapper.none(),
                DEPENDENCY_UNAVAILABLE);
    }
}
