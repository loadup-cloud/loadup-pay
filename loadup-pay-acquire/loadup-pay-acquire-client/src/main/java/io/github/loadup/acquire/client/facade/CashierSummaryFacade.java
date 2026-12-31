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

import io.github.loadup.acquire.client.dto.CashierOrderDTO;
import io.github.loadup.commons.log.annotation.ServiceDigest;
import io.github.loadup.commons.request.query.IdQuery;

/** Requires a verified checkout capability, never a merchant identity or a raw order id alone. */
@ServiceDigest
public interface CashierSummaryFacade {
    @ServiceDigest(response = {"orderId", "state"})
    CashierOrderDTO summary(IdQuery query);
}
