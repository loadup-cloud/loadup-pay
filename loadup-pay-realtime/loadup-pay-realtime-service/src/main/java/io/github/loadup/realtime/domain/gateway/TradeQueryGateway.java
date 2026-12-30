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
package io.github.loadup.realtime.domain.gateway;

import io.github.loadup.commons.domain.PageResult;
import io.github.loadup.realtime.domain.model.TradeLocation;
import io.github.loadup.realtime.domain.model.TradeOrderProjection;
import io.github.loadup.realtime.domain.model.TradePageFilter;
import io.github.loadup.realtime.domain.model.TradePaymentProjection;
import io.github.loadup.realtime.domain.model.TradeRefundProjection;
import io.github.loadup.realtime.domain.model.TradeRefundRequestProjection;
import io.github.loadup.realtime.domain.model.TradeRefundSummary;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Read port for trade order, payment, refund and summary projections. */
public interface TradeQueryGateway {
    Map<String, TradeLocation> locations(String payee, Set<String> orderIds);

    Optional<TradeOrderProjection> findOrder(String payee, String orderId);

    Optional<TradeRefundSummary> findRefundSummary(String payee, String orderId);

    Map<String, TradeRefundSummary> refundSummaries(String payee, Set<String> orderIds);

    PageResult<TradeOrderProjection> orders(TradePageFilter filter);

    PageResult<TradePaymentProjection> payments(TradePageFilter filter);

    PageResult<TradeRefundProjection> refunds(TradePageFilter filter);

    Optional<TradeRefundRequestProjection> findRefundRequest(
            String payee, String refundRequestId, String merchantRefundNo);
}
