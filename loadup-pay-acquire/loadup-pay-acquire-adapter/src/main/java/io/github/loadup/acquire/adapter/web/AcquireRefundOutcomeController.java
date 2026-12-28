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

import io.github.loadup.acquire.app.service.RefundBusinessService;
import io.github.loadup.acquire.client.http.RefundExecutionOutcomeHttpService;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@InternalApi
public class AcquireRefundOutcomeController {
    private final RefundBusinessService refunds;

    public AcquireRefundOutcomeController(RefundBusinessService refunds) {
        this.refunds = refunds;
    }

    @PostMapping(RefundExecutionOutcomeHttpService.PATH)
    public ServiceResult<String> accept(@RequestBody ChannelRefundExecutionDTO result) {
        return ServiceResult.success(refunds.accept(result));
    }
}
