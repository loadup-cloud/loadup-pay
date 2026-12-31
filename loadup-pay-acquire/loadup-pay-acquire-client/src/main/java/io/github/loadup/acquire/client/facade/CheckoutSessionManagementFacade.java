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

import io.github.loadup.acquire.client.command.CheckoutSessionRevokeCommand;
import io.github.loadup.acquire.client.dto.CheckoutSessionRevocationDTO;
import io.github.loadup.acquire.client.dto.CheckoutSessionStatusDTO;
import io.github.loadup.acquire.client.query.CheckoutSessionRevocationPageQuery;
import io.github.loadup.commons.log.annotation.ServiceDigest;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.PageDTO;

/**
 * Checkout session inspection and security revocation; revocation never alters payment state.
 */
@ServiceDigest
public interface CheckoutSessionManagementFacade {
    CheckoutSessionStatusDTO detail(IdQuery query);

    CheckoutSessionRevocationDTO revoke(CheckoutSessionRevokeCommand command);

    /** Reads one page and its count in a local read-only snapshot. Call outside a transaction. */
    PageDTO<CheckoutSessionRevocationDTO> revocations(CheckoutSessionRevocationPageQuery query);
}
