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

import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.payment.client.dto.PaymentStatementDTO;
import io.github.loadup.payment.client.query.PaymentStatementQuery;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * Declarative HTTP client for the payment service's official statement source.
 */
@HttpExchange(accept = "application/json", contentType = "application/json")
public interface PaymentStatementHttpService {
    String DOWNLOAD_PATH = "/api/internal/v1/payment/statements/download";

    @PostExchange(DOWNLOAD_PATH)
    SuccessResponse<PaymentStatementDTO> download(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization, @RequestBody PaymentStatementQuery request);
}
