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
package io.github.loadup.admin.web;

import io.github.loadup.commons.result.PageResponse;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.realtime.client.dto.TradeDetailDTO;
import io.github.loadup.realtime.client.dto.TradeOrderDTO;
import io.github.loadup.realtime.client.dto.TradePaymentDTO;
import io.github.loadup.realtime.client.dto.TradeRefundDTO;
import io.github.loadup.realtime.client.dto.TradeRefundRequestDTO;
import io.github.loadup.realtime.client.http.MerchantTradeQueryHttpService;
import io.github.loadup.realtime.client.query.TradeDetailQuery;
import io.github.loadup.realtime.client.query.TradeOrderPageQuery;
import io.github.loadup.realtime.client.query.TradePaymentPageQuery;
import io.github.loadup.realtime.client.query.TradeRefundPageQuery;
import io.github.loadup.realtime.client.query.TradeRefundRequestDetailQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Operator trade queries scoped to the configured merchant identity. */
@RestController
@RequestMapping("/api/trades")
@Tag(name = "Trade query management")
public class TradeQueryManagementController {
    private final MerchantTradeQueryHttpService realtime;
    private final ManagementResponses responses;
    private final String merchantId;

    public TradeQueryManagementController(
            MerchantTradeQueryHttpService realtime,
            ManagementResponses responses,
            @Value("${loadup.admin.trade.merchant-id}") String merchantId) {
        this.realtime = realtime;
        this.responses = responses;
        this.merchantId = merchantId;
    }

    @PostMapping("/detail")
    @PreAuthorize("hasAuthority('pay:realtime:trade:read')")
    @Operation(summary = "Read one projected trade with its refund summary")
    public ResponseEntity<SuccessResponse<TradeDetailDTO>> detail(@RequestBody TradeDetailQuery query) {
        var result = responses.required(() -> realtime.detail(new TradeDetailQuery(merchantId, query.orderId())));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(result));
    }

    @PostMapping("/orders")
    @PreAuthorize("hasAuthority('pay:realtime:trade:read')")
    @Operation(summary = "Page projected orders for the configured merchant")
    public ResponseEntity<PageResponse<TradeOrderDTO>> orders(@RequestBody TradeOrderPageQuery query) {
        var result = realtime.orders(new TradeOrderPageQuery(
                merchantId,
                query.merchantOrderNo(),
                query.createdFrom(),
                query.createdTo(),
                query.state(),
                query.page(),
                query.size()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(responses.tradePage(result));
    }

    @PostMapping("/payments")
    @PreAuthorize("hasAuthority('pay:realtime:trade:read')")
    @Operation(summary = "Page projected payments for the configured merchant")
    public ResponseEntity<PageResponse<TradePaymentDTO>> payments(@RequestBody TradePaymentPageQuery query) {
        var result = realtime.payments(new TradePaymentPageQuery(
                merchantId,
                query.orderId(),
                query.state(),
                query.createdFrom(),
                query.createdTo(),
                query.page(),
                query.size()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(responses.tradePage(result));
    }

    @PostMapping("/refunds")
    @PreAuthorize("hasAuthority('pay:realtime:trade:read')")
    @Operation(summary = "Page projected refunds for the configured merchant")
    public ResponseEntity<PageResponse<TradeRefundDTO>> refunds(@RequestBody TradeRefundPageQuery query) {
        var result = realtime.refunds(new TradeRefundPageQuery(
                merchantId,
                query.orderId(),
                query.refundRequestId(),
                query.state(),
                query.createdFrom(),
                query.createdTo(),
                query.page(),
                query.size()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(responses.tradePage(result));
    }

    @PostMapping("/refund-requests/detail")
    @PreAuthorize("hasAuthority('pay:realtime:trade:read')")
    @Operation(summary = "Read one projected refund request for the configured merchant")
    public ResponseEntity<SuccessResponse<TradeRefundRequestDTO>> refundRequest(
            @RequestBody TradeRefundRequestDetailQuery query) {
        var result = responses.required(() -> realtime.refundRequest(
                new TradeRefundRequestDetailQuery(merchantId, query.refundRequestId(), query.merchantRefundNo())));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(result));
    }
}
