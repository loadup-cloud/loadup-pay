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
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.payment.app.service.RefundExecutionAcceptanceService;
import io.github.loadup.payment.client.command.RefundExecutionCommand;
import io.github.loadup.payment.client.http.RefundExecutionHttpService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@InternalApi
@RequestMapping(RefundExecutionHttpService.BASE_PATH)
public class RefundExecutionController {
    private final RefundExecutionAcceptanceService executions;

    public RefundExecutionController(RefundExecutionAcceptanceService executions) {
        this.executions = executions;
    }

    @PostMapping("/accept")
    public ServiceResult<ChannelRefundExecutionDTO> accept(@Valid @RequestBody RefundExecutionCommand command) {
        return ServiceResult.success(executions.accept(command));
    }

    @PostMapping("/detail")
    public ServiceResult<ChannelRefundExecutionDTO> detail(@Valid @RequestBody IdQuery query) {
        return ServiceResult.success(executions.detail(query.id()));
    }
}
