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

import io.github.loadup.acquire.client.command.AcquireOrderCreateCommand;
import io.github.loadup.acquire.client.command.DirectPayRecoverCommand;
import io.github.loadup.acquire.client.dto.AcquireOrderDTO;
import io.github.loadup.commons.log.annotation.ServiceDigest;
import io.github.loadup.commons.request.query.IdQuery;

/** Independently implemented creation/read slice of the full order lifecycle. */
@ServiceDigest
public interface AcquireOrderCreationFacade {
    @ServiceDigest(
            request = {"p0.amountMinor", "p0.currency"},
            response = {"orderId", "state"})
    AcquireOrderDTO create(AcquireOrderCreateCommand command);

    AcquireOrderDTO createDirectPay(DirectPayRecoverCommand command);

    /**
     * Resume an existing DIRECT_PAY A0 intent; absence must never allocate another order identity.
     */
    AcquireOrderDTO resumeDirectPay(DirectPayRecoverCommand command);

    AcquireOrderDTO detail(IdQuery query);
}
