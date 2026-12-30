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
package io.github.loadup.merchantcenter.contract.adapter.web;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionAuthorizeCommand;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionDTO;
import io.github.loadup.merchantcenter.client.contract.facade.OrderAdmissionFacade;
import io.github.loadup.merchantcenter.client.contract.http.OrderAdmissionHttpService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Internal order admission endpoint. */
@RestController
@InternalApi
@Tag(name = "Internal order admissions")
public class OrderAdmissionController {
    private final OrderAdmissionFacade admissions;

    public OrderAdmissionController(OrderAdmissionFacade admissions) {
        this.admissions = admissions;
    }

    @PostMapping(OrderAdmissionHttpService.AUTHORIZE_PATH)
    @Operation(summary = "Authorize an order using the original creation intent")
    public ServiceResult<OrderAdmissionDTO> authorize(@Valid @RequestBody OrderAdmissionAuthorizeCommand command) {
        return ServiceResult.success(admissions.authorize(command));
    }

    @PostMapping(OrderAdmissionHttpService.DETAIL_PATH)
    @Operation(summary = "Read an existing admission for its verified owner")
    public ServiceResult<OrderAdmissionDTO> detail(@Valid @RequestBody IdQuery query) {
        return ServiceResult.success(admissions.detail(query));
    }
}
