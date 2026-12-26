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
import static io.github.loadup.acquire.app.service.CheckoutFixtures.OWNER;
import static io.github.loadup.acquire.app.service.CheckoutFixtures.UnitTransactions;
import static io.github.loadup.acquire.app.service.CheckoutFixtures.admission;
import static io.github.loadup.acquire.app.service.CheckoutFixtures.clock;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.converter.AcquireOrderConverter;
import io.github.loadup.acquire.app.converter.PaymentEventConverter;
import io.github.loadup.acquire.app.converter.PaymentInitiationConverter;
import io.github.loadup.acquire.app.converter.PaymentProgressConverter;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.app.port.PaymentAcceptanceRequest;
import io.github.loadup.acquire.app.port.PaymentEventCodec;
import io.github.loadup.acquire.app.port.PaymentInitiationCodec;
import io.github.loadup.acquire.app.port.PaymentOutcomeClient;
import io.github.loadup.acquire.app.port.RefundBusinessStore;
import io.github.loadup.acquire.app.security.AcquireServiceActor;
import io.github.loadup.acquire.client.command.PaymentProgressRefreshCommand;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.OrderFeeGateway;
import io.github.loadup.acquire.domain.gateway.PaymentEventReceiptGateway;
import io.github.loadup.acquire.domain.gateway.PaymentOutcomeGateway;
import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.AllocationState;
import io.github.loadup.acquire.domain.model.OrderPaymentAllocation;
import io.github.loadup.acquire.domain.model.OrderPaymentChange;
import io.github.loadup.acquire.domain.model.PaymentEventReceipt;
import io.github.loadup.acquire.domain.model.PaymentIntent;
import io.github.loadup.acquire.domain.model.PaymentOutcomeReceipt;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.acquire.domain.model.StoredPaymentAllocation;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.event.BusinessEventTypes;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.event.payment.PaymentOutcomeEventDTO;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentCloseDTO;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentOutcomeDTO;
import io.github.loadup.contracts.payment.PaymentSettlementFactsDTO;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.client.command.PaymentCloseCommand;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentOutcomeEventServiceTest {
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PaymentEventConverter.class.getPackageName());
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final OrderCreationGateway orders = mock(OrderCreationGateway.class);
    final PaymentOutcomeGateway allocations = mock(PaymentOutcomeGateway.class);
    final OrderFeeGateway fees = mock(OrderFeeGateway.class);
    final OrderSnapshotEvents snapshots = mock(OrderSnapshotEvents.class);
    final PaymentOutcomeClient payment = mock(PaymentOutcomeClient.class);
    final PaymentEventReceiptGateway events = mock(PaymentEventReceiptGateway.class);
    final PaymentInitiationCodec intents = mock(PaymentInitiationCodec.class);
    final OrderCreationCodec admissions = mock(OrderCreationCodec.class);
    final PaymentEventCodec digests = mock(PaymentEventCodec.class);
    final AtomicReference<StoredAcquireOrder> order = new AtomicReference<>();
    final AtomicReference<StoredPaymentAllocation> allocation = new AtomicReference<>();
    final AtomicReference<PaymentOutcomeReceipt> outcome = new AtomicReference<>();
    final AtomicReference<PaymentSettlementFactsDTO> facts = new AtomicReference<>();
    final AtomicReference<AcquireServiceActor> actor =
            new AtomicReference<>(new AcquireServiceActor("payment", Set.of("pay:acquire:payment:outcome")));
    final Map<String, PaymentEventReceipt> accepted = new HashMap<>();
    final UnitTransactions manager = new UnitTransactions();
    final OrderCreationTransactions transactions = new OrderCreationTransactions(manager);
    final AtomicInteger ids = new AtomicInteger();
    final RefundBusinessStore refunds = mock(RefundBusinessStore.class);
    final PaymentOutcomeOperations operations = new PaymentOutcomeOperations(
            orders,
            allocations,
            refunds,
            fees,
            payment,
            intents,
            admissions,
            context.getBean(PaymentInitiationConverter.class),
            context.getBean(PaymentProgressConverter.class),
            context.getBean(AcquireOrderConverter.class),
            transactions,
            () -> "outcome-" + ids.incrementAndGet(),
            validation.getValidator(),
            clock(NOW),
            snapshots,
            mock(RefundBusinessEvents.class),
            mock(MerchantNotificationEvents.class));
    final PaymentOutcomeEventService service = new PaymentOutcomeEventService(
            actor::get,
            payment,
            orders,
            allocations,
            events,
            operations,
            digests,
            context.getBean(PaymentEventConverter.class),
            transactions,
            () -> "event-" + ids.incrementAndGet(),
            clock(NOW),
            "payment");
    PaymentAcceptanceRequest command;

    void prepare(long amount, PaymentState state) {
        var original = CheckoutFixtures.order(AcquireOrderState.INIT, UnpaidOrderAction.CLOSE, NOW.plusMinutes(10));
        var intent = new PaymentIntent(
                "allocation",
                "payment",
                "merchant/" + OWNER,
                "action",
                "f".repeat(64),
                PaymentAmounts.cnyAmount(amount, "CNY"));
        var held = original.order().reservePayment(intent, NOW);
        order.set(context.getBean(PaymentProgressConverter.class).withOrder(original, held.order()));
        allocation.set(new StoredPaymentAllocation(held.allocation(), OWNER, "intent", "d".repeat(64), 0));
        command = new PaymentAcceptanceRequest(
                "payment",
                "order",
                "allocation",
                "admission",
                "merchant",
                amount,
                "CNY",
                "f".repeat(64),
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
                null,
                context.getBean(PaymentInitiationConverter.class).toAdmitted(original, admission()),
                original.subject(),
                BusinessTime.external(original.order().orderDueAt()));
        facts.set(new PaymentSettlementFactsDTO(
                new PaymentExecutionDTO(
                        "payment",
                        "order",
                        "allocation",
                        amount,
                        "CNY",
                        state,
                        "attempt",
                        null,
                        "proof",
                        2,
                        BusinessTime.external(NOW)),
                "operation",
                "merchant",
                state != PaymentState.SUCCEEDED));
    }

    @Test
    void checkoutPaymentConvergesFromThePersistedOwnerWithoutAnActiveBrowserSession() {
        prepare(4000, PaymentState.SUCCEEDED);
        var stored = allocation.get();
        var original = stored.allocation();
        var scoped = new OrderPaymentAllocation(
                original.id(),
                original.orderId(),
                original.paymentId(),
                "checkout/session",
                original.actionKey(),
                original.requestDigest(),
                original.amount(),
                original.state(),
                original.paymentSourceVersion());
        allocation.set(new StoredPaymentAllocation(
                scoped, stored.callerScopeHash(), stored.intentPayload(), stored.payloadHash(), stored.rowVersion()));
        service.accept(event("checkout-delivery"));
        assertEquals(4000, order.get().order().paidAmountMinor());
        assertEquals(0, order.get().order().paymentReservedMinor());
        assertEquals(AllocationState.CONSUMED, allocation.get().allocation().state());
    }

    EventEnvelope<PaymentOutcomeEventDTO> event(String delivery) {
        return financialEvent(delivery);
    }

    EventEnvelope<PaymentOutcomeEventDTO> legacyEvent(String delivery) {
        var f = facts.get();
        var p = f.payment();
        return new EventEnvelope<>(
                delivery,
                p.terminalEvidenceId(),
                "payment",
                PaymentOutcomeEventService.TYPE,
                1,
                "payment",
                p.version(),
                BusinessTime.external(NOW),
                new PaymentOutcomeEventDTO(
                        "payment",
                        "order",
                        "allocation",
                        f.limitOperationId(),
                        f.payeeMerchantId(),
                        p.amountMinor(),
                        "CNY",
                        p.state(),
                        p.version(),
                        p.terminalEvidenceId(),
                        f.executionFenced(),
                        null));
    }

    @BeforeEach
    void setup() {
        prepare(10000, PaymentState.SUCCEEDED);
        doAnswer(c -> {
                    active();
                    return null;
                })
                .when(refunds)
                .registerCollection(any());
        when(orders.findOrder("order")).thenAnswer(c -> Optional.of(order.get()));
        when(orders.lockOrder("order")).thenAnswer(c -> {
            active();
            return order.get();
        });
        when(allocations.findPayment("order", "payment")).thenAnswer(c -> Optional.of(allocation.get()));
        when(allocations.lockPayment("order", "payment")).thenAnswer(c -> {
            active();
            return Optional.of(allocation.get());
        });
        when(allocations.findReceipt("allocation")).thenAnswer(c -> Optional.ofNullable(outcome.get()));
        when(intents.decode(any())).thenAnswer(c -> command);
        when(admissions.decodeAdmission(anyString(), anyString())).thenReturn(admission());
        when(events.find(anyString())).thenAnswer(c -> Optional.ofNullable(accepted.get(c.getArgument(0))));
        when(digests.digest(anyString(), any()))
                .thenAnswer(c ->
                        "%064x".formatted(Integer.toUnsignedLong(Objects.hash(c.getArgument(0), c.getArgument(1)))));
        when(payment.facts("payment")).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return facts.get();
        });
        when(payment.outcome("payment")).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            var f = facts.get();
            return new PaymentOutcomeDTO(
                    f.payment(),
                    f.executionFenced(),
                    f.limitOperationId(),
                    f.payeeMerchantId(),
                    f.payment().state() == PaymentState.SUCCEEDED
                            ? f.payment().initiatedAt().plusSeconds(1)
                            : null);
        });
        doAnswer(c -> {
                    active();
                    OrderPaymentChange changed = c.getArgument(0);
                    order.set(context.getBean(PaymentProgressConverter.class).withOrder(order.get(), changed.order()));
                    var old = allocation.get();
                    allocation.set(new StoredPaymentAllocation(
                            changed.allocation(),
                            old.callerScopeHash(),
                            old.intentPayload(),
                            old.payloadHash(),
                            old.rowVersion() + 1));
                    outcome.set(c.getArgument(2));
                    return null;
                })
                .when(allocations)
                .apply(any(), any(), any(), anyLong());
        doAnswer(c -> {
                    active();
                    PaymentEventReceipt receipt = c.getArgument(0);
                    accepted.put(receipt.deliveryId(), receipt);
                    return null;
                })
                .when(events)
                .insert(any());
        doAnswer(c -> {
                    active();
                    return null;
                })
                .when(fees)
                .confirmPaid(any(), any(), any());
    }

    void active() {
        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
    }

    @AfterEach
    void close() {
        context.close();
        validation.close();
    }

    @Test
    void expiredNeverAcceptedProofReleasesOnlyItsHoldAndPreservesPaidMoneyAndOtherReservations() {
        prepare(4000, PaymentState.INIT);
        var previous = order.get();
        var original = previous.order();
        var partial = new AcquireOrder(
                original.id(),
                original.payeeMerchantId(),
                original.amount(),
                2000L,
                5000L,
                1,
                2,
                AcquireOrderState.PENDING,
                original.orderDueAt(),
                original.unpaidAction(),
                original.paymentPolicy(),
                original.closeEpoch(),
                original.version());
        order.set(context.getBean(PaymentProgressConverter.class).withOrder(previous, partial));
        var scope = new OrderPaymentScope(OWNER);
        var proof = new PaymentCloseDTO("payment", "order", 1L, true, null, "input-expiry-proof");
        var result = operations.applyInputExpiry(scope, "order", "payment", proof);
        Assertions.assertNull(result.payment());
        assertEquals(2000L, order.get().order().paidAmountMinor());
        assertEquals(1000L, order.get().order().paymentReservedMinor());
        assertEquals(1, order.get().order().reservedPaymentCount());
        assertEquals(AcquireOrderState.PENDING, order.get().order().state());
        assertEquals(AllocationState.RELEASED, allocation.get().allocation().state());
        assertTrue(order.get().order().canAcceptNewPayment(NOW));
        operations.applyInputExpiry(scope, "order", "payment", proof);
        verify(allocations, times(1)).apply(any(), any(), any(), anyLong());
        verify(payment, never()).outcome(anyString());
        verify(fees, never()).confirmPaid(any(), any(), any());
    }

    @Test
    void expiryWithoutAnExactFencedProofCannotReleaseMoney() {
        var held = order.get();
        var proof = new PaymentCloseDTO("payment", "order", 1L, false, null, "untrusted-proof");
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(
                                CommonException.class,
                                () -> operations.applyInputExpiry(
                                        new OrderPaymentScope(OWNER), "order", "payment", proof))
                        .getResultCode());
        assertSame(held, order.get());
        verify(allocations, never()).apply(any(), any(), any(), anyLong());
    }

    @Test
    void eventCommitsOriginalAllocationAmountOrderFeeAndSemanticAckInOneTransaction() {
        var ack = service.accept(event("delivery"));
        assertTrue(ack.accepted());
        assertEquals("proof", ack.evidenceId());
        assertEquals(2, ack.paymentVersion());
        assertEquals(AcquireOrderState.PAID, order.get().order().state());
        assertEquals(10000, order.get().order().paidAmountMinor());
        assertEquals(0, order.get().order().paymentReservedMinor());
        assertEquals(AllocationState.CONSUMED, allocation.get().allocation().state());
        assertEquals(ack.orderVersion(), order.get().order().version());
        assertEquals(1, manager.commits);
        verify(fees).confirmPaid(any(), any(), any());
        verify(snapshots).publish("order", order.get().order().version());
    }

    @Test
    void committedDeliveryReplaysItsOriginalAckWithoutDependingOnPaymentAvailability() {
        var e = event("delivery");
        var ack = service.accept(e);
        clearInvocations(payment, allocations, fees, events);
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(payment).facts(anyString());
        assertEquals(ack, service.accept(e));
        verify(payment, never()).facts(anyString());
        verify(allocations, never()).apply(any(), any(), any(), anyLong());
        verifyNoInteractions(fees);
        verify(events, never()).insert(any());
    }

    @Test
    void anotherDeliveryOfTheSameFinancialFactCannotCreditTheAllocationTwice() {
        service.accept(event("one"));
        service.accept(event("two"));
        assertEquals(2, accepted.size());
        assertEquals(10000, order.get().order().paidAmountMinor());
        verify(allocations, times(1)).apply(any(), any(), any(), anyLong());
        verify(fees, times(1)).confirmPaid(any(), any(), any());
        verify(snapshots, times(1)).publish(eq("order"), anyLong());
    }

    @Test
    void eventAfterMerchantRefreshReusesTheAlreadyCommittedOutcomeReceipt() {
        operations.refresh(new OrderPaymentScope(OWNER), new PaymentProgressRefreshCommand("order", "payment"));
        var delivery = event("delivery");
        verify(refunds).registerCollection(delivery.data().financialEvidence());
        service.accept(delivery);
        verify(refunds).reconcileCollection(delivery.data().financialEvidence());
        verify(allocations, times(1)).apply(any(), any(), any(), anyLong());
        verify(fees, times(1)).confirmPaid(any(), any(), any());
    }

    @Test
    void missingCollectionTimeCannotCommitAnObservedSuccess() {
        var f = facts.get();
        when(payment.outcome("payment"))
                .thenReturn(new PaymentOutcomeDTO(f.payment(), false, f.limitOperationId(), f.payeeMerchantId(), null));
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(
                                CommonException.class,
                                () -> operations.refresh(
                                        new OrderPaymentScope(OWNER),
                                        new PaymentProgressRefreshCommand("order", "payment")))
                        .getResultCode());
        verify(allocations, never()).apply(any(), any(), any(), anyLong());
        verifyNoInteractions(refunds);
    }

    @Test
    void closeObservingSuccessRegistersTheVerifiedCollection() {
        var f = facts.get();
        facts.set(new PaymentSettlementFactsDTO(f.payment(), f.limitOperationId(), f.payeeMerchantId(), true));
        operations.applyClose(
                new OrderPaymentScope(OWNER),
                new PaymentCloseCommand("payment", "order", "merchant", "close", 1, "EXPIRED"),
                new PaymentCloseDTO("payment", "order", 1, true, f.payment(), null));
        verify(refunds).registerCollection(financialEvent("closed").data().financialEvidence());
        assertEquals(AcquireOrderState.PAID, order.get().order().state());
    }

    @Test
    void aFencedRefreshAfterAnEventPreservesTheOriginalCollectionIdentity() {
        var delivery = event("payment-success");
        service.accept(delivery);
        var f = facts.get();
        facts.set(new PaymentSettlementFactsDTO(f.payment(), f.limitOperationId(), f.payeeMerchantId(), true));
        operations.refresh(new OrderPaymentScope(OWNER), new PaymentProgressRefreshCommand("order", "payment"));
        var proof = ArgumentCaptor.forClass(PaymentFinancialEvidence.class);
        verify(refunds).reconcileCollection(proof.capture());
        assertTrue(proof.getValue().executionFenced());
        assertTrue(delivery.data().financialEvidence().sameCollection(proof.getValue()));
        verify(allocations, times(1)).apply(any(), any(), any(), anyLong());
    }

    @Test
    void partialSuccessfulPaymentLeavesTheOrderPendingAndDoesNotConfirmTheFullOrderFee() {
        prepare(4000, PaymentState.SUCCEEDED);
        service.accept(event("delivery"));
        verify(refunds).registerCollection(event("delivery").data().financialEvidence());
        assertEquals(AcquireOrderState.PENDING, order.get().order().state());
        assertEquals(4000, order.get().order().paidAmountMinor());
        assertEquals(0, order.get().order().paymentReservedMinor());
        verifyNoInteractions(fees);
    }

    @Test
    void provenNoCollectionReleasesTheOriginalHoldWithoutIncreasingPaidAmount() {
        prepare(4000, PaymentState.FAILED);
        service.accept(event("delivery"));
        assertEquals(0, order.get().order().paidAmountMinor());
        assertEquals(0, order.get().order().paymentReservedMinor());
        assertEquals(AllocationState.RELEASED, allocation.get().allocation().state());
        verifyNoInteractions(fees);
    }

    @Test
    void sameDeliveryCannotChangeTheCanonicalPayloadAfterItWasAccepted() {
        var original = event("delivery");
        service.accept(original);
        var altered = new EventEnvelope<>(
                original.deliveryId(),
                original.businessEventId(),
                original.producer(),
                original.eventType(),
                1,
                original.aggregateId(),
                original.aggregateVersion(),
                original.occurredAt().plusSeconds(1),
                original.data());
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.accept(altered))
                        .getResultCode());
    }

    @Test
    void eventCannotSubstituteAnotherLimitOperationForTheAuthoritativePayment() {
        var original = legacyEvent("delivery");
        var d = original.data();
        var altered = new EventEnvelope<>(
                original.deliveryId(),
                original.businessEventId(),
                original.producer(),
                original.eventType(),
                1,
                original.aggregateId(),
                original.aggregateVersion(),
                original.occurredAt(),
                new PaymentOutcomeEventDTO(
                        d.paymentId(),
                        d.orderId(),
                        d.allocationId(),
                        "other-operation",
                        d.payeeMerchantId(),
                        d.amountMinor(),
                        d.currency(),
                        d.state(),
                        d.paymentVersion(),
                        d.evidenceId(),
                        d.executionFenced(),
                        null));
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.accept(altered))
                        .getResultCode());
        verify(allocations, never()).apply(any(), any(), any(), anyLong());
    }

    @Test
    void staleSourceVersionCannotBeAcknowledgedAsTheCurrentTerminalFact() {
        var original = legacyEvent("delivery");
        var p = facts.get().payment();
        facts.set(new PaymentSettlementFactsDTO(
                new PaymentExecutionDTO(
                        p.paymentId(),
                        p.orderId(),
                        p.allocationId(),
                        p.amountMinor(),
                        p.currency(),
                        p.state(),
                        p.activeAttemptId(),
                        null,
                        p.terminalEvidenceId(),
                        3,
                        p.initiatedAt()),
                "operation",
                "merchant",
                false));
        assertThrows(CommonException.class, () -> service.accept(original));
        assertTrue(accepted.isEmpty());
    }

    @Test
    void wrongServiceOrMissingEventPermissionIsRejectedBeforeFinancialReads() {
        actor.set(new AcquireServiceActor("other-service", Set.of("pay:acquire:payment:outcome")));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.accept(event("delivery")))
                        .getResultCode());
        actor.set(new AcquireServiceActor("payment", Set.of()));
        assertThrows(CommonException.class, () -> service.accept(event("delivery")));
        verifyNoInteractions(orders, allocations, events);
    }

    @Test
    void capacityFailureRollsBackTheOutcomeAndPreventsDeliveryAcknowledgement() {
        doThrow(new CommonException(SNAPSHOT_INVALID)).when(refunds).registerCollection(any());
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.accept(event("capacity-failure")))
                        .getResultCode());
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
        verify(events, never()).insert(any());
        verifyNoInteractions(fees, snapshots);
    }

    @Test
    void snapshotFailureCannotCommitTheFinancialTransitionOrItsEventAck() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(snapshots).publish(anyString(), anyLong());
        assertThrows(CommonException.class, () -> service.accept(event("delivery")));
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
        assertTrue(accepted.isEmpty());
        verify(events, never()).insert(any());
        // Financial rollback still needs real PostgreSQL acceptance; these mocks check the transaction
        // boundary.
    }

    @Test
    void eventReceiptFailureRollsBackTheWholeLocalAcceptanceBoundary() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(events).insert(any());
        assertThrows(CommonException.class, () -> service.accept(event("delivery")));
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
        // Mock maps are not a database rollback proof. Real PostgreSQL acceptance remains required.
    }

    @Test
    void callerCannotHoldAnOuterTransactionWhilePaymentAuthorityIsQueried() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> service.accept(event("delivery")))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(orders, payment, events);
    }

    @Test
    void legacySuccessUsesOriginalDeliveryAndVerifiedCollectionOnce() {
        var legacy = legacyEvent("legacy-delivery");
        var ack = service.accept(legacy);
        assertEquals(ack, service.accept(legacy));
        verify(payment, times(1)).outcome("payment");
        verify(refunds, times(1)).registerCollection(any());
        verify(allocations, times(1)).apply(any(), any(), any(), anyLong());
    }

    @Test
    void successfulOutcomeWithoutCollectionEvidenceCannotCreateRefundableBalance() {
        var original = legacyEvent("incomplete-delivery");
        var f = facts.get();
        when(payment.outcome("payment"))
                .thenReturn(new PaymentOutcomeDTO(f.payment(), false, f.limitOperationId(), f.payeeMerchantId(), null));
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.accept(original))
                        .getResultCode());
    }

    EventEnvelope<PaymentOutcomeEventDTO> financialEvent(String delivery) {
        var legacy = legacyEvent(delivery);
        var d = legacy.data();
        var source = facts.get().payment();
        var proof = new PaymentFinancialEvidence(
                1,
                d.paymentId(),
                d.orderId(),
                d.allocationId(),
                d.operationId(),
                d.payeeMerchantId(),
                d.amountMinor(),
                d.currency(),
                d.state(),
                d.paymentVersion(),
                d.evidenceId(),
                source.activeAttemptId(),
                source.initiatedAt(),
                d.state() == PaymentState.SUCCEEDED ? source.initiatedAt().plusSeconds(1) : null,
                d.executionFenced());
        return new EventEnvelope<>(
                delivery,
                legacy.businessEventId(),
                legacy.producer(),
                BusinessEventTypes.PAYMENT_FINANCIAL,
                1,
                legacy.aggregateId(),
                legacy.aggregateVersion(),
                legacy.occurredAt(),
                d.withFinancialEvidence(proof));
    }

    @Test
    void completeEvidenceConvergesAndReplaysWithoutSourceAvailability() {
        var e = financialEvent("financial-delivery");
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(payment).facts(anyString());
        var ack = service.accept(e);
        assertEquals(ack, service.accept(e));
        assertEquals(10000, order.get().order().paidAmountMinor());
        assertEquals(AllocationState.CONSUMED, allocation.get().allocation().state());
        verify(payment, never()).facts(anyString());
        verify(allocations, times(1)).apply(any(), any(), any(), anyLong());
        verify(fees, times(1)).confirmPaid(any(), any(), any());
        verify(events, times(1)).insert(any());
    }

    @Test
    void completeNoCollectionEvidenceReleasesOnlyTheOriginalHoldWithoutAQuery() {
        prepare(4000, PaymentState.CLOSED);
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(payment).facts(anyString());
        service.accept(financialEvent("financial-close"));
        verifyNoInteractions(refunds);
        assertEquals(0, order.get().order().paidAmountMinor());
        assertEquals(0, order.get().order().paymentReservedMinor());
        assertEquals(AllocationState.RELEASED, allocation.get().allocation().state());
        verify(payment, never()).facts(anyString());
        verifyNoInteractions(fees);
    }

    @Test
    void changedEvidenceCannotReuseAnAcceptedDelivery() {
        var e = financialEvent("financial-delivery");
        service.accept(e);
        var proof = e.data().financialEvidence();
        var changed = new PaymentFinancialEvidence(
                1,
                proof.paymentId(),
                proof.orderId(),
                proof.allocationId(),
                proof.operationId(),
                proof.payeeMerchantId(),
                proof.amountMinor(),
                proof.currency(),
                proof.state(),
                proof.paymentVersion(),
                proof.terminalEvidenceId(),
                proof.activeAttemptId(),
                proof.initiatedAt(),
                proof.succeededAt().plusSeconds(1),
                proof.executionFenced());
        var altered = new EventEnvelope<>(
                e.deliveryId(),
                e.businessEventId(),
                e.producer(),
                e.eventType(),
                e.schemaVersion(),
                e.aggregateId(),
                e.aggregateVersion(),
                e.occurredAt(),
                e.data().withFinancialEvidence(changed));
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.accept(altered))
                        .getResultCode());
        verify(allocations, times(1)).apply(any(), any(), any(), anyLong());
    }

    @Test
    void financialTypeCannotDowngradeToLegacyQueryWhenEvidenceIsMissing() {
        var legacy = legacyEvent("missing-proof");
        var invalid = new EventEnvelope<>(
                legacy.deliveryId(),
                legacy.businessEventId(),
                legacy.producer(),
                BusinessEventTypes.PAYMENT_FINANCIAL,
                1,
                legacy.aggregateId(),
                legacy.aggregateVersion(),
                legacy.occurredAt(),
                legacy.data());
        assertThrows(CommonException.class, () -> service.accept(invalid));
        verifyNoInteractions(orders, allocations, events);
        verify(payment, never()).facts(anyString());
    }

    @Test
    void completeEvidenceDoesNotGrantCallerPermissions() {
        var e = financialEvent("unauthorized");
        actor.set(new AcquireServiceActor("payment", Set.of()));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.accept(e)).getResultCode());
        verifyNoInteractions(orders, allocations, events, payment);
    }
}
