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
package io.github.loadup.acquire.client.facade;

import io.github.loadup.acquire.client.command.CashierPaymentRecoverCommand;
import io.github.loadup.acquire.client.command.CashierPaymentStartCommand;
import io.github.loadup.acquire.client.dto.CashierPaymentDTO;
import io.github.loadup.acquire.client.dto.CashierPaymentRecoveryDTO;
import io.github.loadup.commons.log.annotation.ServiceDigest;
import io.github.loadup.commons.request.query.IdQuery;

/** Business use cases; identity and authorization come from a trusted invocation context. */
@ServiceDigest
public interface CashierFacade extends CashierSummaryFacade {
    @ServiceDigest(
            request = {"p0.orderId", "p0.amountMinor"},
            response = {"orderId", "paymentId", "state"})
    CashierPaymentDTO startPayment(CashierPaymentStartCommand command);

    @ServiceDigest(
            request = {"paymentId=p0.id"},
            response = {"orderId", "paymentId", "state"})
    CashierPaymentDTO paymentProgress(IdQuery query);

    /**
     * Resolve only an existing original action; never allocates another payment or replaces its
     * input.
     */
    @ServiceDigest(
            request = {"p0.orderId"},
            response = {"orderId", "payment.paymentId", "state"})
    CashierPaymentRecoveryDTO recoverPayment(CashierPaymentRecoverCommand command);
}
