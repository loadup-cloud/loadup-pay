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
package io.github.loadup.merchantcenter.client.contract.facade;

import io.github.loadup.commons.log.annotation.ServiceDigest;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionAuthorizeCommand;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionDTO;

/** Business use cases; identity and authorization come from a trusted invocation context. */
@ServiceDigest
public interface OrderAdmissionFacade {
    OrderAdmissionDTO authorize(OrderAdmissionAuthorizeCommand command);

    OrderAdmissionDTO detail(IdQuery query);
}
