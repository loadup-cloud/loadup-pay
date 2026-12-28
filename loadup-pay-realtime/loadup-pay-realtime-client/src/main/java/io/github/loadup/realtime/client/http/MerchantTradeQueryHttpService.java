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

import io.github.loadup.commons.result.PageInfo;
import io.github.loadup.commons.result.Result;
import io.github.loadup.commons.result.SuccessResponse;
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
import java.util.List;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/** Declarative HTTP client for merchant-scoped trade queries. */
@HttpExchange(accept = "application/json", contentType = "application/json")
public interface MerchantTradeQueryHttpService {
    /** Realtime returns either a page or a business failure with no page metadata. */
    record TradePageReply<T>(Result result, List<T> data, PageInfo pageInfo, String traceId) {}

    String BASE_PATH = "/api/realtime/trades";
    String DETAIL_PATH = BASE_PATH + "/detail";
    String ORDERS_PATH = BASE_PATH + "/orders";
    String PAYMENTS_PATH = BASE_PATH + "/payments";
    String REFUNDS_PATH = BASE_PATH + "/refunds";
    String REFUND_REQUEST_DETAIL_PATH = BASE_PATH + "/refund-requests/detail";

    @PostExchange(DETAIL_PATH)
    SuccessResponse<TradeDetailDTO> detail(@RequestBody TradeDetailQuery query);

    @PostExchange(ORDERS_PATH)
    TradePageReply<TradeOrderDTO> orders(@RequestBody TradeOrderPageQuery query);

    @PostExchange(PAYMENTS_PATH)
    TradePageReply<TradePaymentDTO> payments(@RequestBody TradePaymentPageQuery query);

    @PostExchange(REFUNDS_PATH)
    TradePageReply<TradeRefundDTO> refunds(@RequestBody TradeRefundPageQuery query);

    @PostExchange(REFUND_REQUEST_DETAIL_PATH)
    SuccessResponse<TradeRefundRequestDTO> refundRequest(@RequestBody TradeRefundRequestDetailQuery query);
}
