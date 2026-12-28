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
package io.github.loadup.payment.adapter.web;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.payment.client.command.PaymentCaptureCreateCommand;
import io.github.loadup.payment.client.command.PaymentCaptureRetryCommand;
import io.github.loadup.payment.client.dto.PaymentCaptureDTO;
import io.github.loadup.payment.client.dto.PaymentLedgerLineDTO;
import io.github.loadup.payment.client.facade.PaymentCaptureFacade;
import io.github.loadup.payment.client.http.PaymentCaptureHttpService;
import io.github.loadup.payment.client.query.PaymentCaptureLinesQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** HTTP endpoints for internal reconciliation captures. */
@RestController
@InternalApi
@Tag(name = "Internal captures")
public class PaymentCaptureController {
    private final PaymentCaptureFacade paymentCapture;

    public PaymentCaptureController(PaymentCaptureFacade paymentCapture) {
        this.paymentCapture = paymentCapture;
    }

    @PostMapping(PaymentCaptureHttpService.CREATE_PATH)
    @Operation(summary = "Create with verified service identity")
    public ServiceResult<PaymentCaptureDTO> create(@Valid @RequestBody PaymentCaptureCreateCommand request) {
        return ServiceResult.success(paymentCapture.create(request));
    }

    @PostMapping(PaymentCaptureHttpService.RETRY_PATH)
    @Operation(summary = "Retry with verified service identity")
    public ServiceResult<PaymentCaptureDTO> retry(@Valid @RequestBody PaymentCaptureRetryCommand request) {
        return ServiceResult.success(paymentCapture.retry(request));
    }

    @PostMapping(PaymentCaptureHttpService.DETAIL_PATH)
    @Operation(summary = "Detail with verified service identity")
    public ServiceResult<PaymentCaptureDTO> detail(@Valid @RequestBody IdQuery request) {
        return ServiceResult.success(paymentCapture.detail(request));
    }

    @PostMapping(PaymentCaptureHttpService.LINES_PATH)
    @Operation(summary = "Lines with verified service identity")
    public ServiceResult<PageDTO<PaymentLedgerLineDTO>> lines(@Valid @RequestBody PaymentCaptureLinesQuery request) {
        return ServiceResult.success(paymentCapture.lines(request));
    }
}
