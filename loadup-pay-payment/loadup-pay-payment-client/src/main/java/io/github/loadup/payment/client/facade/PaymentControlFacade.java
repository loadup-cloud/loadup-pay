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
package io.github.loadup.payment.client.facade;

import io.github.loadup.commons.log.annotation.ServiceDigest;
import io.github.loadup.contracts.payment.ParentFenceDTO;
import io.github.loadup.contracts.payment.ParentFenceStatusQuery;
import io.github.loadup.contracts.payment.ParentPaymentFenceCommand;
import io.github.loadup.contracts.payment.PaymentCloseCommand;
import io.github.loadup.contracts.payment.PaymentCloseDTO;
import io.github.loadup.contracts.payment.PaymentInputExpireCommand;
import io.github.loadup.contracts.payment.PaymentInputExpiryDTO;

/**
 * Payment control operations: input expiry, durable close and parent close fencing.
 */
@ServiceDigest
public interface PaymentControlFacade {
    PaymentInputExpiryDTO expireInput(PaymentInputExpireCommand command);

    PaymentCloseDTO close(PaymentCloseCommand command);

    ParentFenceDTO fenceParent(ParentPaymentFenceCommand command);

    ParentFenceDTO parentFenceStatus(ParentFenceStatusQuery query);
}
