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
package io.github.loadup.realtime.adapter.web;

import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.realtime.client.dto.TradeDetailDTO;
import io.github.loadup.realtime.client.dto.TradeOrderDTO;
import io.github.loadup.realtime.client.dto.TradePaymentDTO;
import io.github.loadup.realtime.client.dto.TradeRefundDTO;
import io.github.loadup.realtime.client.dto.TradeRefundRequestDTO;
import io.github.loadup.realtime.client.facade.MerchantTradeQueryFacade;
import io.github.loadup.realtime.client.http.MerchantTradeQueryHttpService;
import io.github.loadup.realtime.client.query.TradeDetailQuery;
import io.github.loadup.realtime.client.query.TradeOrderPageQuery;
import io.github.loadup.realtime.client.query.TradePaymentPageQuery;
import io.github.loadup.realtime.client.query.TradeRefundPageQuery;
import io.github.loadup.realtime.client.query.TradeRefundRequestDetailQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Internal service-to-service trade query endpoints. */
@RestController
@InternalApi
@Tag(name = "Internal trade queries")
public class TradeQueryInternalController {
    private static final String SERVICE_READ = "hasAuthority('pay:realtime:trade:read')"
            + " and authentication.credentials.getClaimAsString('principal_type') == 'SERVICE'";

    private final MerchantTradeQueryFacade facade;

    public TradeQueryInternalController(MerchantTradeQueryFacade facade) {
        this.facade = facade;
    }

    @PostMapping(MerchantTradeQueryHttpService.DETAIL_PATH)
    @PreAuthorize(SERVICE_READ)
    @Operation(summary = "Read the projected order header and independent refund summary")
    public ServiceResult<TradeDetailDTO> detail(@Valid @RequestBody TradeDetailQuery query) {
        return ServiceResult.success(facade.detail(query));
    }

    @PostMapping(MerchantTradeQueryHttpService.ORDERS_PATH)
    @PreAuthorize(SERVICE_READ)
    @Operation(summary = "Page projected orders within the verified service scope")
    public ServiceResult<PageDTO<TradeOrderDTO>> orders(@Valid @RequestBody TradeOrderPageQuery query) {
        return ServiceResult.success(facade.page(query));
    }

    @PostMapping(MerchantTradeQueryHttpService.PAYMENTS_PATH)
    @PreAuthorize(SERVICE_READ)
    @Operation(summary = "Page individual projected payments within the verified service scope")
    public ServiceResult<PageDTO<TradePaymentDTO>> payments(@Valid @RequestBody TradePaymentPageQuery query) {
        return ServiceResult.success(facade.payments(query));
    }

    @PostMapping(MerchantTradeQueryHttpService.REFUNDS_PATH)
    @PreAuthorize(SERVICE_READ)
    @Operation(summary = "Page independent child refunds within the verified service scope")
    public ServiceResult<PageDTO<TradeRefundDTO>> refunds(@Valid @RequestBody TradeRefundPageQuery query) {
        return ServiceResult.success(facade.refunds(query));
    }

    @PostMapping(MerchantTradeQueryHttpService.REFUND_REQUEST_DETAIL_PATH)
    @PreAuthorize(SERVICE_READ)
    @Operation(summary = "Read one projected refund request by request id or merchant refund number")
    public ServiceResult<TradeRefundRequestDTO> refundRequest(@Valid @RequestBody TradeRefundRequestDetailQuery query) {
        return ServiceResult.success(facade.refundRequest(query));
    }
}
