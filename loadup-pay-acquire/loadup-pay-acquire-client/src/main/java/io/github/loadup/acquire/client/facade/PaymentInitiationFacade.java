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

import io.github.loadup.acquire.client.command.PaymentStartCommand;
import io.github.loadup.acquire.client.dto.PaymentStartDTO;
import io.github.loadup.commons.log.annotation.ServiceDigest;

/** Start one fixed merchant payment action. An accepted INIT is not proof of collection. */
@ServiceDigest
public interface PaymentInitiationFacade {
    @ServiceDigest(
            request = {"p0.orderId", "p0.amountMinor"},
            response = {"orderId", "paymentId", "state"})
    PaymentStartDTO startPayment(PaymentStartCommand command);
}
