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

import io.github.loadup.acquire.client.command.CashierPaymentRecoverCommand;
import io.github.loadup.acquire.client.command.CashierPaymentStartCommand;
import io.github.loadup.acquire.client.dto.CashierPaymentDTO;
import io.github.loadup.acquire.client.dto.CashierPaymentRecoveryDTO;
import io.github.loadup.acquire.client.facade.CashierFacade;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Cashier checkout capability payment endpoints. */
@RestController
@InternalApi
@PreAuthorize("hasAuthority('pay:acquire:cashier') and authentication.credentials.subject == 'cashier'"
        + " and authentication.credentials.getClaimAsString('principal_type') == 'SERVICE'")
@RequestMapping("/api/internal/v1/acquire/cashier/payments")
@Tag(name = "Checkout capability payments")
public class CashierPaymentController {
    private final CashierFacade facade;

    public CashierPaymentController(CashierFacade facade) {
        this.facade = facade;
    }

    @PostMapping("/start")
    @Operation(summary = "Reserve one manual amount using a fixed action key within the original checkout session")
    public ServiceResult<CashierPaymentDTO> start(@Valid @RequestBody CashierPaymentStartCommand command) {
        return ServiceResult.success(facade.startPayment(command));
    }

    @PostMapping("/progress")
    @Operation(summary = "Read and converge only a payment created by this original checkout session; id is paymentId")
    public ServiceResult<CashierPaymentDTO> progress(@Valid @RequestBody IdQuery query) {
        return ServiceResult.success(facade.paymentProgress(query));
    }

    @PostMapping("/recover")
    @Operation(
            summary = "Resolve the original action after a lost response without reserving money or replacing payer"
                    + " input")
    public ServiceResult<CashierPaymentRecoveryDTO> recover(@Valid @RequestBody CashierPaymentRecoverCommand command) {
        return ServiceResult.success(facade.recoverPayment(command));
    }
}
