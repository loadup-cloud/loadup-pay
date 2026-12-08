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
package io.github.loadup.payment.client.http;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.payment.client.command.RefundExecutionCommand;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

@HttpExchange(url = RefundExecutionHttpService.BASE_PATH, contentType = "application/json")
public interface RefundExecutionHttpService {
    String BASE_PATH = "/api/internal/v1/payment/refund-executions";

    @PostExchange("/accept")
    SuccessResponse<ChannelRefundExecutionDTO> accept(@RequestBody RefundExecutionCommand request);

    /** Reads by Acquire allocation id. */
    @PostExchange("/detail")
    SuccessResponse<ChannelRefundExecutionDTO> detail(@RequestBody IdQuery query);
}
