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

import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.payment.client.command.PaymentRecoveryRetryCommand;
import io.github.loadup.payment.client.dto.PaymentFailedRecoveryPageDTO;
import io.github.loadup.payment.client.dto.PaymentRecoveryRetryDTO;
import io.github.loadup.payment.client.dto.PaymentRecoveryTaskDTO;
import io.github.loadup.payment.client.facade.PaymentRecoveryOperationsFacade;
import io.github.loadup.payment.client.http.PaymentRecoveryOperationsHttpService;
import io.github.loadup.payment.client.query.PaymentFailedRecoveryQuery;
import io.github.loadup.payment.client.query.PaymentRecoveryTaskQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** HTTP endpoints for audited payment recovery operations. */
@RestController
@RequestMapping(PaymentRecoveryOperationsHttpService.BASE_PATH)
@Tag(name = "Audited payment recovery operations")
public class PaymentRecoveryOperationsController {
    private final PaymentRecoveryOperationsFacade facade;

    public PaymentRecoveryOperationsController(PaymentRecoveryOperationsFacade facade) {
        this.facade = facade;
    }

    @PostMapping("/failed")
    @Operation(summary = "List failed payment, child refund, or financial delivery tasks")
    public ResponseEntity<SuccessResponse<PaymentFailedRecoveryPageDTO>> failed(
            @Valid @RequestBody PaymentFailedRecoveryQuery query) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(facade.failed(query)));
    }

    @PostMapping("/detail")
    @Operation(
            summary = "Inspect one original payment native task; requires an authorized SERVICE and recovery"
                    + " read permission")
    public ResponseEntity<SuccessResponse<PaymentRecoveryTaskDTO>> detail(
            @Valid @RequestBody PaymentRecoveryTaskQuery query) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(facade.detail(query)));
    }

    @PostMapping("/retry")
    @Operation(
            summary = "Audit and retry a current FAILED task with exact observed preconditions; never changes a"
                    + " financial status")
    public ResponseEntity<SuccessResponse<PaymentRecoveryRetryDTO>> retry(
            @Valid @RequestBody PaymentRecoveryRetryCommand command,
            @RequestHeader(name = PaymentRecoveryOperationsHttpService.OPERATOR_HEADER, required = false)
                    String operatorId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(facade.retry(command, operatorId)));
    }
}
