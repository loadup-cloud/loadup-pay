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
package io.github.loadup.realtime.client.facade;

import io.github.loadup.commons.log.annotation.ServiceDigest;
import io.github.loadup.commons.result.PageDTO;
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

/** Business use cases; identity and authorization come from a trusted invocation context. */
@ServiceDigest
public interface MerchantTradeQueryFacade {
    TradeDetailDTO detail(TradeDetailQuery query);

    PageDTO<TradeOrderDTO> page(TradeOrderPageQuery query);

    PageDTO<TradePaymentDTO> payments(TradePaymentPageQuery query);

    PageDTO<TradeRefundDTO> refunds(TradeRefundPageQuery query);

    TradeRefundRequestDTO refundRequest(TradeRefundRequestDetailQuery query);
}
