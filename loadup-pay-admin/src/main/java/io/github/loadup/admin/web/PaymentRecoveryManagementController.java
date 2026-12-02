/*
 * Copyright (C) 2026 LoadUp Cloud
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
package io.github.loadup.admin.web;

import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.payment.client.command.PaymentRecoveryRetryCommand;
import io.github.loadup.payment.client.dto.PaymentFailedRecoveryPageDTO;
import io.github.loadup.payment.client.dto.PaymentRecoveryRetryDTO;
import io.github.loadup.payment.client.dto.PaymentRecoveryTaskDTO;
import io.github.loadup.payment.client.http.PaymentRecoveryOperationsHttpService;
import io.github.loadup.payment.client.query.PaymentFailedRecoveryQuery;
import io.github.loadup.payment.client.query.PaymentRecoveryTaskQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/payment/recovery/tasks")
@Tag(name = "Payment recovery management")
public class PaymentRecoveryManagementController {
    private final PaymentRecoveryOperationsHttpService payment;
    private final ManagementResponses responses;
    private final ManagementAuthorization authorization;

    public PaymentRecoveryManagementController(
            PaymentRecoveryOperationsHttpService payment,
            ManagementResponses responses,
            ManagementAuthorization authorization) {
        this.payment = payment;
        this.responses = responses;
        this.authorization = authorization;
    }

    @PostMapping("/failed")
    @PreAuthorize("hasAuthority('pay:payment:recovery:read')")
    @Operation(summary = "List current failed payment or refund recovery tasks")
    public ResponseEntity<SuccessResponse<PaymentFailedRecoveryPageDTO>> failed(
            @Valid @RequestBody PaymentFailedRecoveryQuery query) {
        var result = responses.required(() -> payment.failed(authorization.bearer("payment"), query));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(result));
    }

    @PostMapping("/detail")
    @PreAuthorize("hasAuthority('pay:payment:recovery:read')")
    @Operation(summary = "Inspect one payment or refund recovery task")
    public ResponseEntity<SuccessResponse<PaymentRecoveryTaskDTO>> detail(
            @Valid @RequestBody PaymentRecoveryTaskQuery query) {
        var result = responses.required(() -> payment.detail(authorization.bearer("payment"), query));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(result));
    }

    @PostMapping("/retry")
    @PreAuthorize("hasAuthority('pay:payment:recovery:retry')")
    @Operation(summary = "Retry a failed task using its observed task identity and scheduling state")
    public ResponseEntity<SuccessResponse<PaymentRecoveryRetryDTO>> retry(
            @Valid @RequestBody PaymentRecoveryRetryCommand command) {
        var result = responses.required(() -> payment.retry(authorization.bearer("payment"), command));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(result));
    }
}
