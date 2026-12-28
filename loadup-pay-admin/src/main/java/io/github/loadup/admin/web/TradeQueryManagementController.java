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
import io.github.loadup.realtime.client.security.RealtimePermissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Operator trade queries authorized by UPMS permissions. */
@RestController
@RequestMapping("/api/trades")
@PreAuthorize("hasAuthority('" + RealtimePermissions.TRADE_READ + "')")
@Tag(name = "Trade query management")
public class TradeQueryManagementController {
    private final MerchantTradeQueryHttpService realtime;
    private final ManagementResponses responses;

    public TradeQueryManagementController(MerchantTradeQueryHttpService realtime, ManagementResponses responses) {
        this.realtime = realtime;
        this.responses = responses;
    }

    @PostMapping("/detail")
    @Operation(summary = "Read one projected trade with its refund summary")
    public SuccessResponse<TradeDetailDTO> detail(@Valid @RequestBody TradeDetailQuery query) {
        return SuccessResponse.of(responses.required(() -> realtime.detail(query)));
    }

    @PostMapping("/orders")
    @Operation(summary = "Page projected orders")
    public PageResponse<TradeOrderDTO> orders(@Valid @RequestBody TradeOrderPageQuery query) {
        return PageResponse.of(responses.required(() -> realtime.orders(query)));
    }

    @PostMapping("/payments")
    @Operation(summary = "Page projected payments")
    public PageResponse<TradePaymentDTO> payments(@Valid @RequestBody TradePaymentPageQuery query) {
        return PageResponse.of(responses.required(() -> realtime.payments(query)));
    }

    @PostMapping("/refunds")
    @Operation(summary = "Page projected refunds")
    public PageResponse<TradeRefundDTO> refunds(@Valid @RequestBody TradeRefundPageQuery query) {
        return PageResponse.of(responses.required(() -> realtime.refunds(query)));
    }

    @PostMapping("/refund-requests/detail")
    @Operation(summary = "Read one projected refund request")
    public SuccessResponse<TradeRefundRequestDTO> refundRequest(
            @Valid @RequestBody TradeRefundRequestDetailQuery query) {
        return SuccessResponse.of(responses.required(() -> realtime.refundRequest(query)));
    }
}
