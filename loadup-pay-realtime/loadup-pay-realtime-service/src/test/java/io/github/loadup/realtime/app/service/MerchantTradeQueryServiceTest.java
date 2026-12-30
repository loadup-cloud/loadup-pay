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
package io.github.loadup.realtime.app.service;

import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.NOT_FOUND;
import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.QUERY_FORBIDDEN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.domain.PageResult;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.realtime.app.converter.TradeProjectionConverter;
import io.github.loadup.realtime.app.security.RealtimeActor;
import io.github.loadup.realtime.client.query.TradeDetailQuery;
import io.github.loadup.realtime.client.query.TradeOrderPageQuery;
import io.github.loadup.realtime.client.query.TradePaymentPageQuery;
import io.github.loadup.realtime.client.query.TradeRefundPageQuery;
import io.github.loadup.realtime.client.query.TradeRefundRequestDetailQuery;
import io.github.loadup.realtime.domain.gateway.TradeQueryGateway;
import io.github.loadup.realtime.domain.model.SourceVersion;
import io.github.loadup.realtime.domain.model.TradeOrderProjection;
import io.github.loadup.realtime.domain.model.TradePageFilter;
import io.github.loadup.realtime.domain.model.TradeRefundSummary;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class MerchantTradeQueryServiceTest {
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TradeProjectionConverter.class.getPackageName());
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final TradeQueryGateway queries = mock(TradeQueryGateway.class);
    final AtomicReference<RealtimeActor> actor =
            new AtomicReference<>(new RealtimeActor(null, "merchant", Set.of("pay:realtime:trade:read")));
    final MerchantTradeQueryService service = new MerchantTradeQueryService(
            actor::get,
            queries,
            context.getBean(TradeProjectionConverter.class),
            new RealtimeTransactions(new RealtimeFixtures.Transactions()),
            validation.getValidator());

    TradeOrderProjection order() {
        return new TradeOrderProjection(
                "order",
                "merchant",
                "M1",
                PaymentAmounts.cnyAmount(1000, "CNY"),
                0,
                0,
                "PENDING",
                RealtimeFixtures.NOW.minusMinutes(1),
                RealtimeFixtures.NOW,
                new SourceVersion("acquire", "AcquireOrder", "order", 2),
                RealtimeFixtures.NOW,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    @BeforeEach
    void setup() {
        when(queries.findOrder("merchant", "order")).thenReturn(Optional.of(order()));
        when(queries.findRefundSummary("merchant", "order")).thenReturn(Optional.empty());
    }

    @AfterEach
    void close() {
        context.close();
        validation.close();
    }

    @Test
    void detailDoesNotFabricateZeroRefundTotalsWhenTheIndependentSummaryIsMissing() {
        var value = service.detail(new TradeDetailQuery("merchant", "order"));
        assertNull(value.refundSummary());
        assertNull(value.order().refundedMinor());
        assertNull(value.order().netReceivedMinor());
        assertNull(value.order().refundSourceVersion());
        assertEquals("UNAVAILABLE", value.order().amountStatus().name());
    }

    @Test
    void summaryAheadOfOrderIsExposedWithoutClampingOrRewritingEitherSource() {
        when(queries.findRefundSummary("merchant", "order"))
                .thenReturn(Optional.of(new TradeRefundSummary(
                        "order",
                        "merchant",
                        "CNY",
                        100,
                        0,
                        new SourceVersion("acquire", "OrderRefundSummary", "order", 5),
                        RealtimeFixtures.NOW)));
        var value = service.detail(new TradeDetailQuery("merchant", "order")).order();
        assertEquals(-100, value.netReceivedMinor());
        assertEquals(100, value.refundedMinor());
        assertEquals("OUT_OF_SYNC", value.amountStatus().name());
        assertEquals(2, value.orderSourceVersion());
        assertEquals(5, value.refundSourceVersion());
    }

    @Test
    void merchantFilterCannotAuthorizeAnotherMerchant() {
        assertSame(
                QUERY_FORBIDDEN,
                assertThrows(
                                CommonException.class,
                                () -> service.detail(new TradeDetailQuery("other-merchant", "order")))
                        .getResultCode());
        verifyNoInteractions(queries);
    }

    @Test
    void merchantQueriesMayOmitPayeeButStayScopedToTokenMerchant() {
        var value = service.detail(new TradeDetailQuery(null, "order"));
        assertEquals("order", value.order().orderId());
        verify(queries).findOrder("merchant", "order");
        verify(queries).findRefundSummary("merchant", "order");
    }

    @Test
    void serviceCredentialsReadGloballyAndMayNarrowByMerchant() {
        actor.set(new RealtimeActor("admin", null, Set.of("pay:realtime:trade:read")));
        when(queries.findOrder(null, "order")).thenReturn(Optional.of(order()));
        when(queries.findRefundSummary(null, "order")).thenReturn(Optional.empty());
        when(queries.findOrder("other", "order")).thenReturn(Optional.empty());
        when(queries.findRefundSummary("other", "order")).thenReturn(Optional.empty());

        var global = service.detail(new TradeDetailQuery(null, "order"));
        assertEquals("order", global.order().orderId());
        assertSame(
                NOT_FOUND,
                assertThrows(CommonException.class, () -> service.detail(new TradeDetailQuery("other", "order")))
                        .getResultCode());
        verify(queries).findOrder(null, "order");
        verify(queries).findOrder("other", "order");
    }

    @Test
    void serviceCredentialsNeedTradeReadPermission() {
        actor.set(new RealtimeActor("admin", null, Set.of()));
        assertSame(
                QUERY_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.detail(new TradeDetailQuery(null, "order")))
                        .getResultCode());
        verifyNoInteractions(queries);
    }

    @Test
    void serviceCredentialPagesCanUseGlobalScopeAndOptionalMerchantFilter() {
        actor.set(new RealtimeActor("admin", null, Set.of("pay:realtime:trade:read")));
        var filters = new ArrayList<TradePageFilter>();
        when(queries.payments(any())).thenAnswer(call -> {
            filters.add(call.getArgument(0));
            return new PageResult<>(List.of(), 0, 1, 20);
        });

        service.payments(new TradePaymentPageQuery(null, null, null, null, null, 1, 20, null, null, null));
        service.payments(new TradePaymentPageQuery("merchant", null, null, null, null, 1, 20, null, null, null));

        assertEquals(2, filters.size());
        assertNull(filters.get(0).payeeMerchantId());
        assertEquals("merchant", filters.get(1).payeeMerchantId());
    }

    @Test
    void globalOrderPageUsesUnscopedOrderAndSummaryQueries() {
        actor.set(new RealtimeActor("admin", null, Set.of("pay:realtime:trade:read")));
        when(queries.orders(any())).thenAnswer(call -> {
            TradePageFilter filter = call.getArgument(0);
            assertNull(filter.payeeMerchantId());
            return new PageResult<>(List.of(order()), 1, 1, 20);
        });
        when(queries.refundSummaries(null, Set.of("order"))).thenReturn(Map.of());

        var page = service.page(new TradeOrderPageQuery(null, null, null, null, null, 1, 20, null, null, null));

        assertEquals(1L, page.getPageInfo().totalCount());
        verify(queries).refundSummaries(null, Set.of("order"));
    }

    @Test
    void globalRefundRequestRejectsMerchantRefundNumberWithoutMerchantFilter() {
        actor.set(new RealtimeActor("admin", null, Set.of("pay:realtime:trade:read")));
        assertSame(
                INVALID_ARGUMENT,
                assertThrows(
                                CommonException.class,
                                () -> service.refundRequest(new TradeRefundRequestDetailQuery(null, null, "mr-1")))
                        .getResultCode());
        verifyNoInteractions(queries);
    }

    @Test
    void globalRefundRequestByIdQueriesWithoutMerchantFilter() {
        actor.set(new RealtimeActor("admin", null, Set.of("pay:realtime:trade:read")));
        when(queries.findRefundRequest(null, "request", null)).thenReturn(Optional.empty());
        assertSame(
                NOT_FOUND,
                assertThrows(
                                CommonException.class,
                                () -> service.refundRequest(new TradeRefundRequestDetailQuery(null, "request", null)))
                        .getResultCode());
        verify(queries).findRefundRequest(null, "request", null);
    }

    @Test
    void paymentPaginationDoesNotRequireAnOrderProjectionAndUsesTrustedMerchantScope() {
        when(queries.payments(any())).thenAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            TradePageFilter filter = call.getArgument(0);
            assertEquals("merchant", filter.payeeMerchantId());
            assertEquals(20, filter.size());
            return new PageResult<>(List.of(), 0, 1, 20);
        });
        assertTrue(service.payments(
                        new TradePaymentPageQuery("merchant", null, null, null, null, null, null, null, null, null))
                .getData()
                .isEmpty());
        verify(queries, never()).findOrder(anyString(), anyString());
    }

    @Test
    void missingOrderDoesNotBecomeASyntheticHeaderFromAChildPayment() {
        when(queries.findOrder("merchant", "order")).thenReturn(Optional.empty());
        assertSame(
                NOT_FOUND,
                assertThrows(CommonException.class, () -> service.detail(new TradeDetailQuery("merchant", "order")))
                        .getResultCode());
    }

    @Test
    void pageBoundsAreRejectedInsteadOfSilentlyTruncatingChildCollections() {
        assertThrows(
                CommonException.class,
                () -> new TradePaymentPageQuery("merchant", null, null, null, null, 0, 20, null, null, null));
        assertThrows(
                CommonException.class,
                () -> new TradeRefundPageQuery("merchant", null, null, null, null, null, 1, 101, null, null, null));
    }

    @Test
    void reversedTimeRangeCannotReachTheQueryGateway() {
        assertThrows(
                CommonException.class,
                () -> service.payments(new TradePaymentPageQuery(
                        "merchant",
                        null,
                        null,
                        BusinessTime.external(RealtimeFixtures.NOW),
                        BusinessTime.external(RealtimeFixtures.NOW.minusDays(1)),
                        1,
                        20,
                        null,
                        null,
                        null)));
        verifyNoInteractions(queries);
    }
}
