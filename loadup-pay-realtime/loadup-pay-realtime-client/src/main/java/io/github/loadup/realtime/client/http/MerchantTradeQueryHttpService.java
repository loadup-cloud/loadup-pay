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
package io.github.loadup.realtime.client.http;

import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.realtime.client.dto.TradeDetailDTO;
import io.github.loadup.realtime.client.dto.TradeOrderDTO;
import io.github.loadup.realtime.client.dto.TradePaymentDTO;
import io.github.loadup.realtime.client.dto.TradeRefundDTO;
import io.github.loadup.realtime.client.dto.TradeRefundRequestDTO;
import io.github.loadup.realtime.client.query.TradeDetailQuery;
import io.github.loadup.realtime.client.query.TradeOrderPageQuery;
import io.github.loadup.realtime.client.query.TradePaymentPageQuery;
import io.github.loadup.realtime.client.query.TradeRefundPageQuery;
import io.github.loadup.realtime.client.query.TradeRefundRequestDetailQuery;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/** Declarative HTTP client for internal realtime trade queries. */
@HttpExchange(accept = "application/json", contentType = "application/json")
public interface MerchantTradeQueryHttpService {
    String BASE_PATH = "/api/internal/v1/realtime/trades";
    String DETAIL_PATH = BASE_PATH + "/detail";
    String ORDERS_PATH = BASE_PATH + "/orders";
    String PAYMENTS_PATH = BASE_PATH + "/payments";
    String REFUNDS_PATH = BASE_PATH + "/refunds";
    String REFUND_REQUEST_DETAIL_PATH = BASE_PATH + "/refund-requests/detail";

    @PostExchange(DETAIL_PATH)
    ServiceResult<TradeDetailDTO> detail(@RequestBody TradeDetailQuery query);

    @PostExchange(ORDERS_PATH)
    ServiceResult<PageDTO<TradeOrderDTO>> orders(@RequestBody TradeOrderPageQuery query);

    @PostExchange(PAYMENTS_PATH)
    ServiceResult<PageDTO<TradePaymentDTO>> payments(@RequestBody TradePaymentPageQuery query);

    @PostExchange(REFUNDS_PATH)
    ServiceResult<PageDTO<TradeRefundDTO>> refunds(@RequestBody TradeRefundPageQuery query);

    @PostExchange(REFUND_REQUEST_DETAIL_PATH)
    ServiceResult<TradeRefundRequestDTO> refundRequest(@RequestBody TradeRefundRequestDetailQuery query);
}
