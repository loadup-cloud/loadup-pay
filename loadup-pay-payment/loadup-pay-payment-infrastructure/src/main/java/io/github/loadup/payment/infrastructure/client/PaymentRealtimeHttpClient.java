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

import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.database.TransactionGuard;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.contracts.event.payment.PaymentSnapshotEventDTO;
import io.github.loadup.payment.app.port.PaymentRealtimeClient;
import io.github.loadup.realtime.client.dto.ProjectionAckDTO;
import io.github.loadup.realtime.client.http.RealtimeHttpService;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/** HTTP implementation of the realtime client facade. */
@Component
public class PaymentRealtimeHttpClient implements PaymentRealtimeClient {
    private final RealtimeHttpService realtimeHttp;
    private final HttpTemplate http;

    public PaymentRealtimeHttpClient(RealtimeHttpService realtimeHttp, HttpTemplate http) {
        this.realtimeHttp = realtimeHttp;
        this.http = http;
    }

    @Override
    public ProjectionAckDTO apply(EventEnvelope<PaymentSnapshotEventDTO> event, Duration budget) {
        return exchange(budget, () -> realtimeHttp.payment(event));
    }

    private ProjectionAckDTO exchange(Duration budget, Supplier<ServiceResult<ProjectionAckDTO>> call) {
        TransactionGuard.requireAbsent(INVALID_STATE);
        return ServiceInvoker.invokeLocal(
                () -> http.withDeadline(budget, call), RemoteErrorMapper.none(), DEPENDENCY_UNAVAILABLE);
    }
}
