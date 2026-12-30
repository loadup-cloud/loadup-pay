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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.realtime.client.dto.TradeDetailDTO;
import io.github.loadup.realtime.client.dto.TradeOrderDTO;
import io.github.loadup.realtime.client.dto.TradePaymentDTO;
import io.github.loadup.realtime.client.dto.TradeRefundDTO;
import io.github.loadup.realtime.client.dto.TradeRefundRequestDTO;
import io.github.loadup.realtime.client.error.RealtimeResultCodeEnum;
import io.github.loadup.realtime.client.http.MerchantTradeQueryHttpService;
import io.github.loadup.realtime.client.query.TradeDetailQuery;
import io.github.loadup.realtime.client.query.TradeOrderPageQuery;
import io.github.loadup.realtime.client.query.TradePaymentPageQuery;
import io.github.loadup.realtime.client.query.TradeRefundPageQuery;
import io.github.loadup.realtime.client.query.TradeRefundRequestDetailQuery;
import java.util.List;
import org.junit.jupiter.api.Test;

class TradeQueryManagementControllerTest {
    private final MerchantTradeQueryHttpService realtime = mock(MerchantTradeQueryHttpService.class);
    private final TradeQueryManagementController controller =
            new TradeQueryManagementController(realtime, new ManagementResponses());

    @Test
    void forwardsPageQueriesUnchangedWithOrWithoutMerchantFilter() {
        var orderQuery = new TradeOrderPageQuery(null, "M1", null, null, null, 1, 20, null, null, null);
        var paymentQuery = new TradePaymentPageQuery("merchant-1", "order", null, null, null, 1, 20, null, null, null);
        var refundQuery = new TradeRefundPageQuery(null, null, "request", null, null, null, 1, 20, null, null, null);
        var order = mock(TradeOrderDTO.class);
        var payment = mock(TradePaymentDTO.class);
        var refund = mock(TradeRefundDTO.class);
        when(realtime.orders(same(orderQuery)))
                .thenReturn(ServiceResult.success(PageDTO.of(List.of(order), 1L, 1, 20)));
        when(realtime.payments(same(paymentQuery)))
                .thenReturn(ServiceResult.success(PageDTO.of(List.of(payment), 1L, 1, 20)));
        when(realtime.refunds(same(refundQuery)))
                .thenReturn(ServiceResult.success(PageDTO.of(List.of(refund), 1L, 1, 20)));

        var orders = controller.orders(orderQuery);
        assertThat(orders.data()).containsExactly(order);
        assertThat(orders.pageInfo().totalCount()).isEqualTo(1L);
        assertThat(controller.payments(paymentQuery).data()).containsExactly(payment);
        assertThat(controller.refunds(refundQuery).data()).containsExactly(refund);

        verify(realtime).orders(same(orderQuery));
        verify(realtime).payments(same(paymentQuery));
        verify(realtime).refunds(same(refundQuery));
    }

    @Test
    void forwardsDetailQueriesUnchanged() {
        var detailQuery = new TradeDetailQuery(null, "order");
        var refundRequestQuery = new TradeRefundRequestDetailQuery("merchant-1", null, "refund-no");
        var detail = mock(TradeDetailDTO.class);
        var refundRequest = mock(TradeRefundRequestDTO.class);
        when(realtime.detail(same(detailQuery))).thenReturn(ServiceResult.success(detail));
        when(realtime.refundRequest(same(refundRequestQuery))).thenReturn(ServiceResult.success(refundRequest));

        assertThat(controller.detail(detailQuery).data()).isSameAs(detail);
        assertThat(controller.refundRequest(refundRequestQuery).data()).isSameAs(refundRequest);

        verify(realtime).detail(same(detailQuery));
        verify(realtime).refundRequest(same(refundRequestQuery));
    }

    @Test
    void mapsRealtimeBusinessFailures() {
        var detailQuery = new TradeDetailQuery(null, "order");
        var refundRequestQuery = new TradeRefundRequestDetailQuery("merchant-1", null, "refund-no");
        var orderQuery = new TradeOrderPageQuery(null, "M1", null, null, null, 1, 20, null, null, null);
        var denied = ServiceResult.<TradeDetailDTO>failure(RealtimeResultCodeEnum.QUERY_FORBIDDEN);
        var refundDenied = ServiceResult.<TradeRefundRequestDTO>failure(RealtimeResultCodeEnum.QUERY_FORBIDDEN);
        var orderDenied = ServiceResult.<PageDTO<TradeOrderDTO>>failure(RealtimeResultCodeEnum.QUERY_FORBIDDEN);
        when(realtime.detail(same(detailQuery))).thenReturn(denied);
        when(realtime.refundRequest(same(refundRequestQuery))).thenReturn(refundDenied);
        when(realtime.orders(same(orderQuery))).thenReturn(orderDenied);

        assertThatThrownBy(() -> controller.detail(detailQuery))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure ->
                                assertThat(failure.getResultCode()).isEqualTo(RealtimeResultCodeEnum.QUERY_FORBIDDEN));
        assertThatThrownBy(() -> controller.refundRequest(refundRequestQuery))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure ->
                                assertThat(failure.getResultCode()).isEqualTo(RealtimeResultCodeEnum.QUERY_FORBIDDEN));
        assertThatThrownBy(() -> controller.orders(orderQuery))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure ->
                                assertThat(failure.getResultCode()).isEqualTo(RealtimeResultCodeEnum.QUERY_FORBIDDEN));

        verify(realtime).detail(same(detailQuery));
        verify(realtime).refundRequest(same(refundRequestQuery));
        verify(realtime).orders(same(orderQuery));
    }
}
