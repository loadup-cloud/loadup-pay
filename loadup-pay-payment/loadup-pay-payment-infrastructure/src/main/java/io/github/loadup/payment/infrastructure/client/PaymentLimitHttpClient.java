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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.EXECUTION_FENCED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.LIMIT_EXCEEDED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.LIMIT_RESERVATION_EXPIRED;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.contracts.payment.limit.LimitExecutionPermitDTO;
import io.github.loadup.contracts.payment.limit.LimitExecutionVerificationDTO;
import io.github.loadup.contracts.payment.limit.LimitReleaseDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationDTO;
import io.github.loadup.limitcenter.client.command.LimitBeginExecutionCommand;
import io.github.loadup.limitcenter.client.command.LimitConfirmCommand;
import io.github.loadup.limitcenter.client.command.LimitExecutionVerifyCommand;
import io.github.loadup.limitcenter.client.command.LimitReleaseCommand;
import io.github.loadup.limitcenter.client.command.LimitReserveCommand;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.payment.app.port.PaymentLimitExecution;
import io.github.loadup.payment.app.port.PaymentLimitSettlement;
import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** HTTP implementation of limit execution, settlement and refund restoration. */
@Component
public class PaymentLimitHttpClient implements PaymentLimitExecution, PaymentLimitSettlement {
    private static final RemoteErrorMapper LIMIT_ERRORS = RemoteErrorMapper.of(Map.of(
            "LIMIT_EXCEEDED", LIMIT_EXCEEDED,
            "LIMIT_RESERVATION_EXPIRED", LIMIT_RESERVATION_EXPIRED,
            "LIMIT_EXECUTION_FENCED", EXECUTION_FENCED,
            "LIMIT_IDEMPOTENCY_CONFLICT", IDEMPOTENCY_CONFLICT));
    private final LimitCenterHttpService limitCenterHttp;
    private final HttpTemplate http;

    public PaymentLimitHttpClient(LimitCenterHttpService limitCenterHttp, HttpTemplate http) {
        this.limitCenterHttp = limitCenterHttp;
        this.http = http;
    }

    @Override
    public LimitReservationDTO reserve(LimitReserveCommand command) {
        return exchange(() -> limitCenterHttp.reserve(command));
    }

    @Override
    public LimitExecutionPermitDTO begin(LimitBeginExecutionCommand command) {
        return exchange(() -> limitCenterHttp.begin(command));
    }

    @Override
    public LimitExecutionVerificationDTO verify(LimitExecutionVerifyCommand command) {
        return exchange(() -> limitCenterHttp.verify(command));
    }

    @Override
    public LimitReservationDTO confirm(LimitConfirmCommand command, Duration budget) {
        return exchange(budget, () -> limitCenterHttp.confirm(command));
    }

    @Override
    public LimitReleaseDTO release(LimitReleaseCommand command, Duration budget) {
        return exchange(budget, () -> limitCenterHttp.release(command));
    }

    private <R> R exchange(Supplier<ServiceResult<R>> call) {
        return invoke(call);
    }

    private <R> R exchange(Duration budget, Supplier<ServiceResult<R>> call) {
        return invoke(() -> http.withDeadline(budget, call));
    }

    private <R> R invoke(Supplier<ServiceResult<R>> call) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        try {
            return ServiceInvoker.invoke(call, LIMIT_ERRORS, DEPENDENCY_UNAVAILABLE);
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
