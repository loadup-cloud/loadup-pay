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
package io.github.loadup.limitcenter.adapter.web;

import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivateCommand;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivationDTO;
import io.github.loadup.contracts.payment.limit.LimitExecutionPermitDTO;
import io.github.loadup.contracts.payment.limit.LimitExecutionVerificationDTO;
import io.github.loadup.contracts.payment.limit.LimitReleaseDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationDTO;
import io.github.loadup.contracts.payment.limit.LimitRestoreDTO;
import io.github.loadup.limitcenter.client.command.LimitBeginExecutionCommand;
import io.github.loadup.limitcenter.client.command.LimitConfirmCommand;
import io.github.loadup.limitcenter.client.command.LimitExecutionVerifyCommand;
import io.github.loadup.limitcenter.client.command.LimitExpireCommand;
import io.github.loadup.limitcenter.client.command.LimitRefundRestoreCommand;
import io.github.loadup.limitcenter.client.command.LimitReleaseCommand;
import io.github.loadup.limitcenter.client.command.LimitReserveCommand;
import io.github.loadup.limitcenter.client.facade.LimitExecutionFacade;
import io.github.loadup.limitcenter.client.facade.LimitPolicyFacade;
import io.github.loadup.limitcenter.client.facade.LimitRefundFacade;
import io.github.loadup.limitcenter.client.facade.LimitReservationFacade;
import io.github.loadup.limitcenter.client.facade.LimitSettlementFacade;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.limitcenter.client.query.LimitOperationQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Internal limit policy, reservation, execution, settlement and refund endpoints. */
@RestController
@InternalApi
@Tag(name = "Internal limit operations")
public class LimitCenterController {
    private final LimitPolicyFacade limitPolicy;
    private final LimitReservationFacade limitReservation;
    private final LimitExecutionFacade limitExecution;
    private final LimitSettlementFacade limitSettlement;
    private final LimitRefundFacade limitRefund;

    public LimitCenterController(
            LimitPolicyFacade limitPolicy,
            LimitReservationFacade limitReservation,
            LimitExecutionFacade limitExecution,
            LimitSettlementFacade limitSettlement,
            LimitRefundFacade limitRefund) {
        this.limitPolicy = limitPolicy;
        this.limitReservation = limitReservation;
        this.limitExecution = limitExecution;
        this.limitSettlement = limitSettlement;
        this.limitRefund = limitRefund;
    }

    @PostMapping(LimitCenterHttpService.ACTIVATE_PATH)
    @Operation(summary = "Activate a limit operation using verified service identity")
    public ServiceResult<LimitPolicyActivationDTO> activate(@Valid @RequestBody LimitPolicyActivateCommand request) {
        return ServiceResult.success(limitPolicy.activate(request));
    }

    @PostMapping(LimitCenterHttpService.RESERVE_PATH)
    @Operation(summary = "Reserve a limit operation using verified service identity")
    public ServiceResult<LimitReservationDTO> reserve(@Valid @RequestBody LimitReserveCommand request) {
        return ServiceResult.success(limitReservation.reserve(request));
    }

    @PostMapping(LimitCenterHttpService.DETAIL_PATH)
    @Operation(summary = "Detail a limit operation using verified service identity")
    public ServiceResult<LimitReservationDTO> detail(@Valid @RequestBody LimitOperationQuery request) {
        return ServiceResult.success(limitReservation.detail(request));
    }

    @PostMapping(LimitCenterHttpService.BEGIN_PATH)
    @Operation(summary = "Begin a limit operation using verified service identity")
    public ServiceResult<LimitExecutionPermitDTO> begin(@Valid @RequestBody LimitBeginExecutionCommand request) {
        return ServiceResult.success(limitExecution.beginExecution(request));
    }

    @PostMapping(LimitCenterHttpService.VERIFY_PATH)
    @Operation(summary = "Verify a limit operation using verified service identity")
    public ServiceResult<LimitExecutionVerificationDTO> verify(
            @Valid @RequestBody LimitExecutionVerifyCommand request) {
        return ServiceResult.success(limitExecution.verifyExecution(request));
    }

    @PostMapping(LimitCenterHttpService.EXPIRE_PATH)
    @Operation(summary = "Expire a limit operation using verified service identity")
    public ServiceResult<LimitReservationDTO> expire(@Valid @RequestBody LimitExpireCommand request) {
        return ServiceResult.success(limitExecution.expire(request));
    }

    @PostMapping(LimitCenterHttpService.CONFIRM_PATH)
    @Operation(summary = "Confirm a limit operation using verified service identity")
    public ServiceResult<LimitReservationDTO> confirm(@Valid @RequestBody LimitConfirmCommand request) {
        return ServiceResult.success(limitSettlement.confirm(request));
    }

    @PostMapping(LimitCenterHttpService.RELEASE_PATH)
    @Operation(summary = "Release a limit operation using verified service identity")
    public ServiceResult<LimitReleaseDTO> release(@Valid @RequestBody LimitReleaseCommand request) {
        return ServiceResult.success(limitSettlement.release(request));
    }

    @PostMapping(LimitCenterHttpService.RESTORE_REFUND_PATH)
    @Operation(summary = "RestoreRefund a limit operation using verified service identity")
    public ServiceResult<LimitRestoreDTO> restoreRefund(@Valid @RequestBody LimitRefundRestoreCommand request) {
        return ServiceResult.success(limitRefund.restoreRefund(request));
    }
}
