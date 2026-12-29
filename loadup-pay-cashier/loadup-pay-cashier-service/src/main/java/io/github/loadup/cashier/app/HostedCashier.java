/*
 * Copyright (C) 2026 LoadUp Cloud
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
package io.github.loadup.cashier.app;

import io.github.loadup.cashier.client.command.CashierPaymentRecoverCommand;
import io.github.loadup.cashier.client.command.CashierPaymentStartCommand;
import io.github.loadup.cashier.client.dto.CashierOrderDTO;
import io.github.loadup.cashier.client.dto.CashierPaymentDTO;
import io.github.loadup.cashier.client.dto.CashierPaymentRecoveryDTO;
import io.github.loadup.cashier.client.error.CashierResultCodeEnum;
import io.github.loadup.cashier.client.facade.CashierFacade;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import org.springframework.stereotype.Service;

@Service
public class HostedCashier implements CashierFacade {
    private final SessionGateway sessions;
    private final RequestContext context;

    public HostedCashier(SessionGateway sessions, RequestContext context) {
        this.sessions = sessions;
        this.context = context;
    }

    @Override
    public CashierOrderDTO summary(IdQuery query) {
        return sessions.summary(context.headers(), query);
    }

    @Override
    public CashierPaymentDTO startPayment(CashierPaymentStartCommand command) {
        var headers = context.headers();
        if (!context.options().contains(command.choice())) {
            throw new CommonException(CashierResultCodeEnum.UNSUPPORTED_CAPABILITY);
        }
        context.attachPayer(headers, command.choice());
        return sessions.start(headers, command);
    }

    @Override
    public CashierPaymentDTO paymentProgress(IdQuery query) {
        return sessions.progress(context.headers(), query);
    }

    @Override
    public CashierPaymentRecoveryDTO recoverPayment(CashierPaymentRecoverCommand command) {
        return sessions.recover(context.headers(), command);
    }
}
