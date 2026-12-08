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
package io.github.loadup.acquire.app.service;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.AMOUNT_EXCEEDED;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.converter.AcquireOrderConverter;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.app.port.RefundBusinessStore;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Allocation;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Capacity;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Request;
import io.github.loadup.acquire.app.security.AcquireServiceActor;
import io.github.loadup.acquire.app.security.MerchantNotificationActor;
import io.github.loadup.acquire.client.command.AcquireRefundCommand;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.OrderFeeGateway;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.payment.PaymentState;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RefundBusinessServiceTest {
    private static final AcquireRefundCommand FULL = new AcquireRefundCommand("order", "refund-no", 10000, "RETURN");
    private final RefundBusinessStore refunds = mock(RefundBusinessStore.class);
    private final OrderCreationGateway orders = mock(OrderCreationGateway.class);
    private final OrderCreationCodec codec = mock(OrderCreationCodec.class);
    private final TaskTemplate tasks = mock(TaskTemplate.class);
    private final RefundBusinessEvents events = mock(RefundBusinessEvents.class);
    private final OrderCreationTransactions tx = mock(OrderCreationTransactions.class);
    private final AtomicInteger ids = new AtomicInteger();
    private final PaymentFinancialEvidence paid = new PaymentFinancialEvidence(
            1,
            "payment",
            "order",
            "pay-allocation",
            "limit",
            "merchant",
            10000,
            "CNY",
            PaymentState.SUCCEEDED,
            2,
            "paid-proof",
            "attempt",
            BusinessTime.external(CheckoutFixtures.NOW.minusMinutes(3)),
            BusinessTime.external(CheckoutFixtures.NOW.minusMinutes(2)),
            false);
    private final RefundBusinessService service = new RefundBusinessService(
            refunds,
            orders,
            codec,
            () -> new MerchantNotificationActor(
                    "MERCHANT_APP", "merchant-client", "merchant", Set.of(RefundBusinessService.CREATE_SCOPE)),
            () -> new AcquireServiceActor("payment", Set.of(RefundBusinessService.OUTCOME_SCOPE)),
            tx,
            tasks,
            events,
            mock(OrderFeeGateway.class),
            mock(AcquireOrderConverter.class),
            mock(MerchantNotificationEvents.class),
            () -> "generated-" + ids.incrementAndGet(),
            CheckoutFixtures.clock(CheckoutFixtures.NOW),
            "payment");

    @BeforeEach
    void setup() {
        when(tx.writeLocal(any()))
                .thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
        when(orders.lockOrder("order"))
                .thenReturn(CheckoutFixtures.order(
                        AcquireOrderState.PAID, UnpaidOrderAction.CLOSE, CheckoutFixtures.NOW.plusMinutes(1)));
        when(codec.decodeAdmission(any(), any())).thenReturn(CheckoutFixtures.admission());
        when(codec.checksum(any())).thenAnswer(call -> DigestUtils.sha256(call.<String>getArgument(0)));
        when(refunds.capacities("order")).thenReturn(List.of(new Capacity(paid, 0, 0, 0)));
    }

    @Test
    void oneFixedIntentRegistersOnePaymentAllocationAndIdenticalRetryReusesIt() {
        var summary = new OrderRefundSummaryEventDTO("order", "merchant", "CNY", 0, 10000, 1);
        when(refunds.summary(any())).thenReturn(summary);
        var snapshot = service.create(FULL);
        assertEquals("INIT", snapshot.state());
        var request = ArgumentCaptor.forClass(Request.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Allocation>> allocations = ArgumentCaptor.forClass(List.class);
        verify(refunds).insert(request.capture(), allocations.capture());
        assertEquals(snapshot, request.getValue().snapshot());
        assertEquals("merchant-client", request.getValue().applicant());
        var allocation = allocations.getValue().getFirst();
        assertEquals("payment", allocation.paymentId());
        assertEquals(10000L, allocation.amountMinor());
        verify(events).publish(eq(snapshot), eq(List.of(allocation)), eq(summary));

        when(refunds.byMerchantNumber("merchant", "refund-no")).thenReturn(Optional.of(request.getValue()));
        assertEquals(snapshot, service.create(FULL));
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(
                                CommonException.class,
                                () -> service.create(new AcquireRefundCommand("order", "refund-no", 9999, "RETURN")))
                        .getResultCode());
        verify(tasks).submit(any());
    }

    @Test
    void anExistingReservationPreventsTheSameFundsBeingRefundedAgain() {
        when(refunds.capacities("order")).thenReturn(List.of(new Capacity(paid, 0, 10000, 1)));
        assertSame(
                AMOUNT_EXCEEDED,
                assertThrows(CommonException.class, () -> service.create(FULL)).getResultCode());
        verify(refunds, never()).insert(any(), any());
        verify(tasks, never()).submit(any());
    }
}
