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
package io.github.loadup.acquire.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.OrderPaymentChange;
import io.github.loadup.acquire.domain.model.OrderPaymentPolicy;
import io.github.loadup.acquire.domain.model.ParentCloseEvidence;
import io.github.loadup.acquire.domain.model.PaymentIntent;
import io.github.loadup.acquire.domain.model.VerifiedPaymentOutcome;
import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.money.Money;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class AcquireOrderTest {
    private static final LocalDateTime DUE = LocalDateTime.of(2026, 10, 21, 12, 0);

    private AcquireOrder order(UnpaidOrderAction action) {
        return AcquireOrder.init(
                "order",
                "merchant",
                Money.ofMinor(10000, "CNY"),
                DUE,
                action,
                new OrderPaymentPolicy(1, 10000, null, false));
    }

    private AcquireOrder constrained(long total, OrderPaymentPolicy policy) {
        return AcquireOrder.init(
                "order", "merchant", Money.ofMinor(total, "CNY"), DUE, UnpaidOrderAction.CLOSE, policy);
    }

    @Test
    void remainingSlotsMustCoverTheBalanceIncludingTheLastPayment() {
        var policy = new OrderPaymentPolicy(1, 60, 2, false);
        assertThrows(DomainViolation.class, () -> constrained(121, policy));
        var order = constrained(100, policy);
        assertThrows(DomainViolation.class, () -> hold(order, "short", 39));
        var partial = pay(order, "first", 40).order();
        assertThrows(DomainViolation.class, () -> hold(partial, "short", 59));
        assertEquals(AcquireOrderState.PAID, pay(partial, "last", 60).order().state());
    }

    @Test
    void minimumCanPreventSplittingEvenWithUnlimitedSlots() {
        var strict = new OrderPaymentPolicy(40, 45, null, false);
        assertThrows(DomainViolation.class, () -> constrained(75, strict));
        var order = constrained(120, strict);
        assertThrows(DomainViolation.class, () -> hold(order, "gap", 45));
        assertEquals(80, hold(order, "valid", 40).order().unallocatedAmountMinor());
        var flexible = constrained(75, new OrderPaymentPolicy(40, 45, 2, true));
        var partial = pay(flexible, "first", 45).order();
        assertThrows(DomainViolation.class, () -> hold(partial, "short", 29));
        assertEquals(AcquireOrderState.PAID, pay(partial, "tail", 30).order().state());
    }

    @Test
    void smallRemainderRequiresConfirmedCollectionEvenAfterReleaseAndRetry() {
        var order = constrained(10000, new OrderPaymentPolicy(3000, 10000, null, true));
        var pending = hold(order, "first", 9900);
        var now = DUE.minusMinutes(2);
        assertEquals(100, pending.order().unallocatedAmountMinor());
        assertEquals(0, pending.order().availableToPayMinor(now, 600));
        var rejected = assertThrows(DomainViolation.class, () -> hold(pending.order(), "early", 100));
        assertEquals(DomainViolation.Reason.INVALID_ARGUMENT, rejected.reason());

        var released = pending.order()
                .applyPaymentOutcome(
                        pending.allocation(),
                        new VerifiedPaymentOutcome(
                                "order",
                                "first",
                                Money.ofMinor(9900, "CNY"),
                                VerifiedPaymentOutcome.Kind.NO_COLLECTION,
                                1,
                                "fenced",
                                true))
                .order();
        assertEquals(10000, released.availableToPayMinor(now, 600));
        assertThrows(DomainViolation.class, () -> hold(released, "small", 100));
        var confirmed = pay(released, "retry", 9900).order();
        assertEquals(100, confirmed.availableToPayMinor(now, 600));
        assertEquals(AcquireOrderState.PAID, pay(confirmed, "tail", 100).order().state());
    }

    @Test
    void parallelPaymentsAtTheMinimumMayLeaveAFutureSmallRemainder() {
        var order = constrained(6100, new OrderPaymentPolicy(3000, 6000, 3, true));
        var pending = hold(order, "first", 3000).order();
        assertEquals(3100, pending.availableToPayMinor(DUE.minusMinutes(2), 600));
        var partial = pay(pending, "second", 3000).order();
        assertThrows(DomainViolation.class, () -> hold(partial, "early", 100));
        assertEquals(0, partial.availableToPayMinor(DUE.minusMinutes(2), 600));
    }

    @Test
    void heldPaymentConsumesASlotUntilFencedRelease() {
        var first = hold(constrained(100, new OrderPaymentPolicy(30, 60, 2, false)), "first", 40);
        assertThrows(DomainViolation.class, () -> hold(first.order(), "short", 30));
        var next = pay(first.order(), "second", 60).order();
        var released = next.applyPaymentOutcome(
                        first.allocation(),
                        new VerifiedPaymentOutcome(
                                "order",
                                "first",
                                Money.ofMinor(40, "CNY"),
                                VerifiedPaymentOutcome.Kind.NO_COLLECTION,
                                1,
                                "fenced",
                                true))
                .order();
        assertEquals(40, released.availableToPayMinor(DUE.minusMinutes(2), 600));
        assertEquals(AcquireOrderState.PAID, pay(released, "retry", 40).order().state());
    }

    @Test
    void settlementBoundsDoNotOverflow() {
        var policy = new OrderPaymentPolicy(1, Long.MAX_VALUE - 1, 2, false);
        assertTrue(policy.canSettle(Long.MAX_VALUE, 0));
        assertFalse(policy.canSettle(Long.MAX_VALUE, 1));
    }

    private OrderPaymentChange hold(AcquireOrder order, String id, long minor) {
        return order.reservePayment(
                new PaymentIntent("a" + id, id, "merchant", id, "digest", Money.ofMinor(minor, "CNY")),
                DUE.minusMinutes(2));
    }

    private OrderPaymentChange pay(AcquireOrder order, String id, long minor) {
        var held = hold(order, id, minor);
        return held.order()
                .applyPaymentOutcome(
                        held.allocation(),
                        new VerifiedPaymentOutcome(
                                "order",
                                id,
                                Money.ofMinor(minor, "CNY"),
                                VerifiedPaymentOutcome.Kind.SUCCEEDED,
                                1,
                                "evidence",
                                false));
    }

    @Test
    void becomesPaidOnlyAfterExactGrossTotalAndDeduplicatesSuccess() {
        var first = pay(order(UnpaidOrderAction.CLOSE), "p1", 3000);
        assertEquals(AcquireOrderState.PENDING, first.order().state());
        var second = pay(first.order(), "p2", 2000);
        assertEquals(5000, second.order().paidAmountMinor());
        var last = pay(second.order(), "p3", 5000);
        assertEquals(AcquireOrderState.PAID, last.order().state());
        var replay = last.order()
                .applyPaymentOutcome(
                        last.allocation(),
                        new VerifiedPaymentOutcome(
                                "order",
                                "p3",
                                Money.ofMinor(5000, "CNY"),
                                VerifiedPaymentOutcome.Kind.SUCCEEDED,
                                2,
                                "evidence",
                                false));
        assertSame(last.order(), replay.order());
        assertEquals(0, replay.order().availableToPayMinor(DUE, 600));
    }

    @Test
    void unknownKeepsAllocationAndCloseRequiresConvergence() {
        var held = order(UnpaidOrderAction.CLOSE)
                .reservePayment(
                        new PaymentIntent("a1", "p1", "merchant", "action", "digest", Money.ofMinor(7000, "CNY")),
                        DUE.minusMinutes(2));
        var unknown = held.order()
                .applyPaymentOutcome(
                        held.allocation(),
                        new VerifiedPaymentOutcome(
                                "order",
                                "p1",
                                Money.ofMinor(7000, "CNY"),
                                VerifiedPaymentOutcome.Kind.UNKNOWN,
                                1,
                                null,
                                false));
        assertEquals(7000, unknown.order().paymentReservedMinor());
        assertThrows(
                DomainViolation.class,
                () -> unknown.order()
                        .reservePayment(
                                new PaymentIntent("a2", "p2", "merchant", "next", "digest", Money.ofMinor(4000, "CNY")),
                                DUE.minusMinutes(2)));
        var closing = unknown.order().requestClose();
        assertThrows(
                DomainViolation.class,
                () -> closing.finishClose(new ParentCloseEvidence("order", closing.closeEpoch(), true, true)));
    }

    @Test
    void shortWindowHidesNewPaymentsButKeepsAnOpenOrderExtendable() {
        var order = order(UnpaidOrderAction.CLOSE);
        var now = DUE.minusSeconds(60);
        assertFalse(order.canAcceptNewPayment(DUE.minusSeconds(61)));
        assertTrue(order.canAcceptNewPayment(DUE.minusSeconds(65)));
        assertFalse(order.canAcceptNewPayment(now));
        assertEquals(0L, order.availableToPayMinor(now, 600));
        var extended = order.extend(DUE.plusMinutes(2), DUE, true, 120, now);
        assertTrue(extended.canAcceptNewPayment(now));
    }

    @Test
    void dueTimeBlocksClosePolicyButKeepPendingCanContinue() {
        assertFalse(order(UnpaidOrderAction.CLOSE).canAcceptNewPayment(DUE));
        assertFalse(order(UnpaidOrderAction.KEEP_PENDING).canAcceptNewPayment(DUE, 30));
        assertFalse(order(UnpaidOrderAction.KEEP_PENDING).canAcceptNewPayment(DUE, 61));
        assertTrue(order(UnpaidOrderAction.KEEP_PENDING).canAcceptNewPayment(DUE, 65));
        assertTrue(order(UnpaidOrderAction.KEEP_PENDING).canAcceptNewPayment(DUE.plusDays(10)));
    }
}
