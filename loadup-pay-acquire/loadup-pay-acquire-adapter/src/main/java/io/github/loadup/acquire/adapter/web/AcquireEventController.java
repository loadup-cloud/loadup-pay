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
package io.github.loadup.acquire.adapter.web;

import io.github.loadup.acquire.client.facade.PaymentOutcomeFacade;
import io.github.loadup.acquire.client.http.AcquireHttpService;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.contracts.event.payment.PaymentOutcomeEventDTO;
import io.github.loadup.contracts.payment.PaymentOutcomeAckDTO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Exposes internal acquire event callbacks. */
@RestController
@InternalApi
@Tag(name = "Internal events")
public class AcquireEventController {
    private final PaymentOutcomeFacade paymentOutcome;

    public AcquireEventController(PaymentOutcomeFacade paymentOutcome) {
        this.paymentOutcome = paymentOutcome;
    }

    @PostMapping(AcquireHttpService.PAYMENT_OUTCOME_PATH)
    @Operation(summary = "PaymentOutcome using verified caller identity")
    public ServiceResult<PaymentOutcomeAckDTO> paymentOutcome(
            @Valid @RequestBody EventEnvelope<PaymentOutcomeEventDTO> request) {
        return ServiceResult.success(paymentOutcome.accept(request));
    }
}
