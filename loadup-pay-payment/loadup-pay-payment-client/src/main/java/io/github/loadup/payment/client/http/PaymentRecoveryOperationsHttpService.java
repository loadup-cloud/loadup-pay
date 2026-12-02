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
package io.github.loadup.payment.client.http;

import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.payment.client.command.PaymentRecoveryRetryCommand;
import io.github.loadup.payment.client.dto.PaymentFailedRecoveryPageDTO;
import io.github.loadup.payment.client.dto.PaymentRecoveryRetryDTO;
import io.github.loadup.payment.client.dto.PaymentRecoveryTaskDTO;
import io.github.loadup.payment.client.query.PaymentFailedRecoveryQuery;
import io.github.loadup.payment.client.query.PaymentRecoveryTaskQuery;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

@HttpExchange(url = PaymentRecoveryOperationsHttpService.BASE_PATH, contentType = "application/json")
public interface PaymentRecoveryOperationsHttpService {
    String BASE_PATH = "/api/payment/operations/recovery/tasks";

    @PostExchange("/failed")
    SuccessResponse<PaymentFailedRecoveryPageDTO> failed(
            @RequestHeader("Authorization") String authorization, @RequestBody PaymentFailedRecoveryQuery query);

    @PostExchange("/detail")
    SuccessResponse<PaymentRecoveryTaskDTO> detail(
            @RequestHeader("Authorization") String authorization, @RequestBody PaymentRecoveryTaskQuery query);

    @PostExchange("/retry")
    SuccessResponse<PaymentRecoveryRetryDTO> retry(
            @RequestHeader("Authorization") String authorization, @RequestBody PaymentRecoveryRetryCommand command);
}
