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

import static io.github.loadup.acquire.app.service.CheckoutFixtures.NOW;
import static io.github.loadup.acquire.app.service.CheckoutFixtures.UnitTransactions;
import static io.github.loadup.acquire.app.service.CheckoutFixtures.clock;
import static io.github.loadup.acquire.app.service.CheckoutFixtures.order;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.converter.AcquireOrderConverter;
import io.github.loadup.acquire.app.converter.CheckoutConverter;
import io.github.loadup.acquire.app.security.CashierActor;
import io.github.loadup.acquire.client.enums.CheckoutSessionState;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.OrderPaymentPolicy;
import io.github.loadup.acquire.domain.model.PaymentIntent;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.contracts.commercial.terms.CheckoutTermsDTO;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class CashierSummaryServiceTest {
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(CheckoutConverter.class.getPackageName());
    final OrderCreationGateway orders = mock(OrderCreationGateway.class);
    final CashierAccess access = mock(CashierAccess.class);
    final CashierChoices choices = mock(CashierChoices.class);

    CashierSummaryService service(LocalDateTime expires) {
        when(access.read(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.eq("ORDER_SUMMARY")))
                .thenReturn(CheckoutFixtures.session(CheckoutSessionState.ACTIVE, expires));
        when(choices.settings(ArgumentMatchers.any()))
                .thenReturn(new CheckoutTermsDTO(false, false, "DEFAULT", List.of()));
        return new CashierSummaryService(
                () -> new CashierActor("session", "order", expires),
                orders,
                context.getBean(AcquireOrderConverter.class),
                context.getBean(CheckoutConverter.class),
                new OrderCreationTransactions(new UnitTransactions()),
                validation.getValidator(),
                clock(NOW),
                access,
                choices);
    }

    @AfterEach
    void close() {
        context.close();
        validation.close();
    }

    @Test
    void summaryContainsNoContractCredentialOrMerchantIdentityAndOffersNoFakeChoices() {
        when(orders.findOrder("order"))
                .thenReturn(
                        Optional.of(order(AcquireOrderState.PENDING, UnpaidOrderAction.CLOSE, NOW.plusMinutes(10))));
        var dto = service(NOW.plusMinutes(5)).summary(new IdQuery("order"));
        assertEquals(2000, dto.paidAmountMinor());
        assertEquals(1, dto.minimumPaymentMinor());
        assertEquals(100000, dto.maximumPaymentMinor());
        assertTrue(dto.allowExactRemainderBelowMin());
        assertNull(dto.remainingPaymentCount());
        assertTrue(dto.choices().isEmpty());
        assertNull(dto.merchantDisplayName());
        var json = JsonUtil.toJson(dto);
        assertFalse(json.contains("contract"));
        assertFalse(json.contains("snapshot"));
        assertFalse(json.contains("merchantOrderNo"));
    }

    @Test
    void bothSummariesHideTheSmallRemainderWhileAnotherPaymentIsPending() {
        var initial = AcquireOrder.init(
                "order",
                "merchant",
                Money.ofMinor(10000, "CNY"),
                NOW.plusMinutes(10),
                UnpaidOrderAction.CLOSE,
                new OrderPaymentPolicy(3000, 10000, null, true));
        var intent = new PaymentIntent("a1", "p1", "merchant", "key", "digest", Money.ofMinor(9900, "CNY"));
        var stored = order(initial.reservePayment(intent, NOW).order());
        when(orders.findOrder("order")).thenReturn(Optional.of(stored));
        var merchant = context.getBean(AcquireOrderConverter.class).toDTO(stored, NOW);
        assertFalse(merchant.canAcceptNewPayment());
        assertEquals(0, merchant.availableToPayMinor());
        var cashier = service(NOW.plusMinutes(5)).summary(new IdQuery("order"));
        assertEquals(9900, cashier.paymentReservedMinor());
        assertEquals(0, cashier.availableToPayMinor());
        assertTrue(cashier.allowExactRemainderBelowMin());
    }

    @Test
    void aCapabilityCannotReadAnotherOrderEvenWithAValidIdQuery() {
        assertThrows(CommonException.class, () -> service(NOW.plusMinutes(5)).summary(new IdQuery("other")));
        verifyNoInteractions(orders);
    }

    @Test
    void paidAndClosedOrdersAreReadableWithoutReopeningOrMutatingThem() {
        for (var state : List.of(AcquireOrderState.PAID, AcquireOrderState.CLOSED)) {
            when(orders.findOrder("order"))
                    .thenReturn(Optional.of(order(state, UnpaidOrderAction.CLOSE, NOW.plusMinutes(10))));
            var dto = service(NOW.plusMinutes(5)).summary(new IdQuery("order"));
            assertEquals(state.name(), dto.state().name());
            assertEquals(0, dto.availableToPayMinor());
        }
        verify(orders, never()).lockOrder(anyString());
    }

    @Test
    void expiryReachedWhileLoadingTheOrderStillPreventsPresentation() {
        when(orders.findOrder("order"))
                .thenReturn(Optional.of(order(AcquireOrderState.INIT, UnpaidOrderAction.CLOSE, NOW.plusMinutes(10))));
        assertThrows(CommonException.class, () -> service(NOW).summary(new IdQuery("order")));
    }
}
