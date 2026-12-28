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
import io.github.loadup.commons.result.PageInfo;
import io.github.loadup.commons.result.Result;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.realtime.client.dto.TradeDetailDTO;
import io.github.loadup.realtime.client.dto.TradeOrderDTO;
import io.github.loadup.realtime.client.dto.TradePaymentDTO;
import io.github.loadup.realtime.client.dto.TradeRefundDTO;
import io.github.loadup.realtime.client.dto.TradeRefundRequestDTO;
import io.github.loadup.realtime.client.error.RealtimeResultCodeEnum;
import io.github.loadup.realtime.client.http.MerchantTradeQueryHttpService;
import io.github.loadup.realtime.client.http.MerchantTradeQueryHttpService.TradePageReply;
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
        var orderQuery = new TradeOrderPageQuery(null, "M1", null, null, null, 1, 20);
        var paymentQuery = new TradePaymentPageQuery("merchant-1", "order", null, null, null, 1, 20);
        var refundQuery = new TradeRefundPageQuery(null, null, "request", null, null, null, 1, 20);
        var info = new PageInfo(0L, 20L, 1L);
        when(realtime.orders(same(orderQuery)))
                .thenReturn(new TradePageReply<TradeOrderDTO>(Result.buildSuccess(), List.of(), info, null));
        when(realtime.payments(same(paymentQuery)))
                .thenReturn(new TradePageReply<TradePaymentDTO>(Result.buildSuccess(), List.of(), info, null));
        when(realtime.refunds(same(refundQuery)))
                .thenReturn(new TradePageReply<TradeRefundDTO>(Result.buildSuccess(), List.of(), info, null));

        assertThat(controller.orders(orderQuery).data()).isEmpty();
        assertThat(controller.payments(paymentQuery).data()).isEmpty();
        assertThat(controller.refunds(refundQuery).data()).isEmpty();

        verify(realtime).orders(same(orderQuery));
        verify(realtime).payments(same(paymentQuery));
        verify(realtime).refunds(same(refundQuery));
    }

    @Test
    void forwardsDetailQueriesUnchanged() {
        var detail = new TradeDetailQuery(null, "order");
        var refundRequest = new TradeRefundRequestDetailQuery("merchant-1", null, "refund-no");
        var denied = Result.buildFailure(RealtimeResultCodeEnum.QUERY_FORBIDDEN);
        when(realtime.detail(same(detail))).thenReturn(new SuccessResponse<TradeDetailDTO>(denied, null));
        when(realtime.refundRequest(same(refundRequest)))
                .thenReturn(new SuccessResponse<TradeRefundRequestDTO>(denied, null));

        assertThatThrownBy(() -> controller.detail(detail)).isInstanceOf(CommonException.class);
        assertThatThrownBy(() -> controller.refundRequest(refundRequest)).isInstanceOf(CommonException.class);

        verify(realtime).detail(same(detail));
        verify(realtime).refundRequest(same(refundRequest));
    }
}
