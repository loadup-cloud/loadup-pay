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
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.payment.client.command.PaymentCaptureCreateCommand;
import io.github.loadup.payment.client.command.PaymentCaptureRetryCommand;
import io.github.loadup.payment.client.dto.PaymentCaptureDTO;
import io.github.loadup.payment.client.dto.PaymentLedgerLineDTO;
import io.github.loadup.payment.client.query.PaymentCaptureLinesQuery;

/**
 * Reconciliation source capture operations; a capture is frozen once sealed or blocked.
 */
@ServiceDigest
public interface PaymentCaptureFacade {
    @ServiceDigest(response = {"captureId", "nativeStatus"})
    PaymentCaptureDTO create(PaymentCaptureCreateCommand command);

    @ServiceDigest(response = {"captureId", "nativeStatus"})
    PaymentCaptureDTO retry(PaymentCaptureRetryCommand command);

    @ServiceDigest(response = {"captureId", "nativeStatus"})
    PaymentCaptureDTO detail(IdQuery query);

    PageDTO<PaymentLedgerLineDTO> lines(PaymentCaptureLinesQuery query);
}
