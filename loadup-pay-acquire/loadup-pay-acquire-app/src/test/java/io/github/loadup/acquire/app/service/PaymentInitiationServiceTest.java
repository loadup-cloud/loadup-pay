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
import static io.github.loadup.acquire.app.service.CheckoutFixtures.order;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.AMOUNT_EXCEEDED;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ORDER_NOT_PAYABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.PAYMENT_EXPIRED;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.UNSUPPORTED_CAPABILITY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.converter.PaymentInitiationConverter;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.app.port.PaymentAcceptanceClient;
import io.github.loadup.acquire.app.port.PaymentAcceptanceRequest;
import io.github.loadup.acquire.app.port.PaymentClosureClient;
import io.github.loadup.acquire.app.port.PaymentInitiationCodec;
import io.github.loadup.acquire.app.security.AcquireActor;
import io.github.loadup.acquire.client.command.PaymentStartCommand;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.PaymentInitiationGateway;
import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.AllocationState;
import io.github.loadup.acquire.domain.model.OrderPaymentAllocation;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.acquire.domain.model.StoredPaymentAllocation;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.payment.ChannelIdentityInteractionDTO;
import io.github.loadup.contracts.payment.ChannelPaymentWindow;
import io.github.loadup.contracts.payment.H5SceneInteractionDTO;
import io.github.loadup.contracts.payment.H5SceneType;
import io.github.loadup.contracts.payment.NoInteractionDTO;
import io.github.loadup.contracts.payment.PayerIdentityType;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentCloseDTO;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentInputDTO;
import io.github.loadup.contracts.payment.PaymentInputExpiryDTO;
import io.github.loadup.contracts.payment.PaymentInputExpiryDisposition;
import io.github.loadup.contracts.payment.PaymentInputLookupDTO;
import io.github.loadup.contracts.payment.PaymentInteractionDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.client.command.PaymentCloseCommand;
import io.github.loadup.payment.client.command.PaymentInputExpireCommand;
import io.github.loadup.payment.client.command.PaymentInputPrepareCommand;
import io.github.loadup.payment.client.query.PaymentInputLookupQuery;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentInitiationServiceTest {
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PaymentInitiationConverter.class.getPackageName());
    final OrderCreationGateway orders = mock(OrderCreationGateway.class);
    final PaymentInitiationGateway allocations = mock(PaymentInitiationGateway.class);
    final OrderCreationCodec hashes = mock(OrderCreationCodec.class);
    final PaymentInitiationCodec codec = mock(PaymentInitiationCodec.class);
    final PaymentAcceptanceClient payment = mock(PaymentAcceptanceClient.class);
    final PaymentClosureClient closure = mock(PaymentClosureClient.class);
    final OrderSnapshotEvents snapshots = mock(OrderSnapshotEvents.class);
    final AllocationRecoveryQueue recovery = mock(AllocationRecoveryQueue.class);
    final AtomicReference<AcquireActor> actor =
            new AtomicReference<>(new AcquireActor(OWNER, Set.of("pay:acquire:payment:start")));
    final AtomicReference<StoredAcquireOrder> order =
            new AtomicReference<>(order(AcquireOrderState.INIT, UnpaidOrderAction.CLOSE, NOW.plusMinutes(10)));
    final Map<String, StoredPaymentAllocation> saved = new HashMap<>();
    final Map<String, PaymentAcceptanceRequest> commands = new HashMap<>();
    final AtomicInteger ids = new AtomicInteger();
    final UnitTransactions tx = new UnitTransactions();

    PaymentInitiationService service(Clock clock) {
        return new PaymentInitiationService(actor::get, operations(clock));
    }

    PaymentInitiationOperations operations(Clock clock) {
        return new PaymentInitiationOperations(
                orders,
                allocations,
                hashes,
                codec,
                payment,
                closure,
                context.getBean(PaymentInitiationConverter.class),
                new OrderCreationTransactions(tx),
                () -> "id-" + ids.incrementAndGet(),
                validation.getValidator(),
                clock,
                snapshots,
                recovery);
    }

    @BeforeEach
    void setup() {
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    StoredPaymentAllocation registered = c.getArgument(0);
                    assertEquals(registered, saved.get(registered.allocation().actionKey()));
                    assertTrue(c.getArgument(1) instanceof LocalDateTime);
                    return null;
                })
                .when(recovery)
                .register(any(), any());
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertEquals(order.get().order().version(), (long) c.getArgument(1));
                    return null;
                })
                .when(snapshots)
                .publish(eq("order"), anyLong());
        when(orders.lockOrder("order")).thenAnswer(c -> order.get());
        when(hashes.decodeAdmission(anyString(), anyString()))
                .thenReturn(admission(true, UnpaidOrderAction.CLOSE, 86400, H5_CHANNELS));
        when(hashes.checksum(anyString()))
                .thenAnswer(c -> HexFormat.of()
                        .formatHex(MessageDigest.getInstance("SHA-256")
                                .digest(((String) c.getArgument(0)).getBytes(StandardCharsets.UTF_8))));
        when(payment.lookupInput(any())).thenReturn(new PaymentInputLookupDTO(false, null));
        when(payment.expireInput(any())).thenAnswer(call -> {
            PaymentInputExpireCommand q = call.getArgument(0);
            return new PaymentInputExpiryDTO(
                    q.paymentId(), q.orderId(), PaymentInputExpiryDisposition.INPUT_ACTIVE, null);
        });
        when(codec.encode(any())).thenAnswer(c -> {
            PaymentAcceptanceRequest value = c.getArgument(0);
            commands.put(value.paymentId(), value);
            return value.paymentId();
        });
        when(codec.decode(any()))
                .thenAnswer(c -> commands.get(((StoredPaymentAllocation) c.getArgument(0)).intentPayload()));
        when(allocations.findAction(eq("order"), anyString(), anyString()))
                .thenAnswer(c -> Optional.ofNullable(saved.get(c.getArgument(2))));
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    AcquireOrder changed = c.getArgument(0);
                    assertEquals(order.get().order().version(), (long) c.getArgument(2));
                    var old = order.get();
                    order.set(new StoredAcquireOrder(
                            changed,
                            old.merchantOrderNo(),
                            old.subject(),
                            old.admission(),
                            old.admittedAt(),
                            old.callerScopeHash(),
                            old.snapshotId(),
                            old.admissionPayload(),
                            old.payloadHash()));
                    StoredPaymentAllocation value = c.getArgument(1);
                    saved.put(value.allocation().actionKey(), value);
                    return null;
                })
                .when(allocations)
                .reserve(any(), any(), anyLong());
        when(payment.accept(any())).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(tx.commits > 0);
            return response(c.getArgument(0));
        });
    }

    @Test
    void aNativeRecoveryRegistrationFailureRollsBackA2BeforeAnyRemoteCall() {
        var failure = new CommonException(DEPENDENCY_UNAVAILABLE);
        Mockito.doThrow(failure).when(recovery).register(any(), any());
        var principal = new PaymentInitiationPrincipal(OWNER, "checkout/session", (stored, creating) -> {});
        var command = h5Command("queue-failure", 4000, new NoInteractionDTO());
        assertSame(
                failure,
                assertThrows(CommonException.class, () -> operations(clock(NOW)).start(principal, command)));
        assertEquals(1, tx.rollbacks);
        verify(payment, never()).accept(any());
        verify(payment, never()).prepareInput(any());
        verifyNoInteractions(snapshots);
    }

    @Test
    void checkoutUsesTheSharedReservationAndOriginalActionWhileKeepingItsOwnScope() {
        var guarded = new ArrayList<Boolean>();
        var owner = actor.get();
        var principal = new PaymentInitiationPrincipal(owner.scopeHash(), "checkout/session", (stored, creating) -> {
            assertEquals(owner.scopeHash(), stored.callerScopeHash());
            guarded.add(creating);
        });
        var command = h5Command("checkout-action", 4000, new NoInteractionDTO());
        var first = operations(clock(NOW)).start(principal, command);
        var second = operations(clock(NOW)).start(principal, command);
        assertEquals(first.paymentId(), second.paymentId());
        assertEquals(
                "checkout/session", saved.get("checkout-action").allocation().actorScope());
        assertEquals(owner.scopeHash(), saved.get("checkout-action").callerScopeHash());
        assertEquals(1, guarded.stream().filter(Boolean::booleanValue).count());
        verify(recovery, times(1)).register(eq(saved.get("checkout-action")), eq(NOW));
        verify(allocations, Mockito.times(1)).reserve(any(), any(), anyLong());
    }

    @Test
    void h5SceneInputIsPreparedOutsideTransactionsAndOnlyOpaqueReferenceIsRetainedAcrossReplay() {
        var interaction = new H5SceneInteractionDTO("203.0.113.10", H5SceneType.IOS);
        var inputCalls = new ArrayList<PaymentInputPrepareCommand>();
        when(payment.prepareInput(any())).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            inputCalls.add(c.getArgument(0));
            return new PaymentInputDTO(
                    "opaque-prepared-input", "a".repeat(64), BusinessTime.external(NOW.plusMinutes(5)));
        });
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    StoredPaymentAllocation prepared = c.getArgument(1);
                    saved.put(prepared.allocation().actionKey(), prepared);
                    return null;
                })
                .when(allocations)
                .attachInput(any(), any());

        var command = h5Command("h5", 4000, interaction);
        var first = service(clock(NOW)).startPayment(command);
        var stored = saved.get("h5");
        var frozen = commands.get(first.paymentId());
        var second = service(clock(NOW.plusMinutes(1))).startPayment(command);

        assertEquals(first.paymentId(), second.paymentId());
        assertEquals("opaque-prepared-input", frozen.preparedInputRef());
        assertEquals("opaque-prepared-input", commands.get(first.paymentId()).preparedInputRef());
        assertEquals(first.paymentId(), stored.intentPayload());
        assertFalse(stored.intentPayload().contains(interaction.payerClientIp()));
        assertEquals(2, inputCalls.size());
        var expectedInput = new PaymentInputPrepareCommand(
                first.paymentId(),
                "order",
                stored.allocation().id(),
                frozen.payeeMerchantId(),
                4000,
                "CNY",
                "h5",
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
                interaction);
        assertEquals(List.of(expectedInput, expectedInput), inputCalls);

        var accepted = ArgumentCaptor.forClass(PaymentAcceptanceRequest.class);
        verify(payment, times(2)).accept(accepted.capture());
        assertTrue(accepted.getAllValues().stream()
                .allMatch(value -> "opaque-prepared-input".equals(value.preparedInputRef())));
        verify(allocations, times(1)).reserve(any(), any(), anyLong());
        verify(allocations, times(1)).attachInput(any(), any());
        verify(snapshots, times(1)).publish(eq("order"), anyLong());
    }

    @Test
    void recoveringALostReplyUsesTheExactFrozenInputAndNeverTakesAnotherHold() {
        var guarded = new ArrayList<Boolean>();
        var principal =
                new PaymentInitiationPrincipal(OWNER, "checkout/session", (stored, creating) -> guarded.add(creating));
        when(payment.prepareInput(any()))
                .thenReturn(
                        new PaymentInputDTO("opaque-input", "a".repeat(64), BusinessTime.external(NOW.plusMinutes(5))));
        doAnswer(call -> {
                    StoredPaymentAllocation prepared = call.getArgument(1);
                    saved.put(prepared.allocation().actionKey(), prepared);
                    return null;
                })
                .when(allocations)
                .attachInput(any(), any());
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(payment).accept(any());
        var command = h5Command("lost", 4000, new H5SceneInteractionDTO("203.0.113.10", H5SceneType.WAP));
        assertThrows(CommonException.class, () -> operations(clock(NOW)).start(principal, command));
        var original = saved.get("lost");
        var frozen = commands.get(original.allocation().paymentId());
        doReturn(response(frozen)).when(payment).accept(frozen);
        clearInvocations(payment, allocations, snapshots);
        guarded.clear();
        var recovered =
                operations(clock(NOW.plusMinutes(1))).recover(principal, "order", "lost", 4000, command.choice());
        assertEquals(PaymentIntentRecovery.State.RESOLVED, recovered.state());
        assertEquals(frozen.paymentId(), recovered.paymentId());
        assertSame(original, saved.get("lost"));
        assertEquals(List.of(false), guarded);
        verify(payment).accept(frozen);
        verify(payment, never()).prepareInput(any());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        verify(allocations, never()).attachInput(any(), any());
        verifyNoInteractions(snapshots);
        assertEquals(4000, order.get().order().paymentReservedMinor());
    }

    @Test
    void missingIntentAndPendingInputAreDistinctAndNeitherIsFinancialEvidence() {
        var principal =
                new PaymentInitiationPrincipal(OWNER, "checkout/session", (stored, creating) -> assertFalse(creating));
        var choice = new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5);
        var absent = operations(clock(NOW)).recover(principal, "order", "unknown", 4000, choice);
        assertEquals(PaymentIntentRecovery.State.NOT_OBSERVED, absent.state());
        assertNull(absent.paymentId());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        when(payment.prepareInput(any())).thenThrow(new CommonException(DEPENDENCY_UNAVAILABLE));
        var start = new PaymentInitiationPrincipal(OWNER, "checkout/session", (stored, creating) -> {});
        assertThrows(
                CommonException.class,
                () -> operations(clock(NOW))
                        .start(
                                start,
                                h5Command(
                                        "pending-input",
                                        4000,
                                        new H5SceneInteractionDTO("203.0.113.10", H5SceneType.WAP))));
        clearInvocations(payment, allocations);
        var pending = operations(clock(NOW)).recover(principal, "order", "pending-input", 4000, choice);
        assertEquals(PaymentIntentRecovery.State.INPUT_REQUIRED, pending.state());
        assertNull(pending.paymentId());
        verify(payment, never()).prepareInput(any());
        verify(payment, never()).accept(any());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        assertEquals(4000, order.get().order().paymentReservedMinor());
    }

    PaymentInitiationPrincipal missingPreparation(String key) {
        var principal = new PaymentInitiationPrincipal(OWNER, "checkout/session", (stored, creating) -> {});
        when(payment.prepareInput(any())).thenThrow(new CommonException(DEPENDENCY_UNAVAILABLE));
        assertThrows(
                CommonException.class,
                () -> operations(clock(NOW))
                        .start(
                                principal,
                                h5Command(key, 4000, new H5SceneInteractionDTO("203.0.113.10", H5SceneType.WAP))));
        clearInvocations(payment, allocations, closure);
        return principal;
    }

    @Test
    void missingInputAtTheOriginalDeadlineRequestsOneStableCloseAndReturnsOnlyItsProof() {
        var principal = missingPreparation("missing-deadline");
        var original = saved.get("missing-deadline");
        var execute = commands.get(original.allocation().paymentId());
        var proof = new PaymentCloseDTO(execute.paymentId(), execute.orderId(), 1L, true, null, "preparation-proof");
        when(closure.close(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            PaymentCloseCommand command = call.getArgument(0);
            assertEquals(execute.paymentId(), command.paymentId());
            assertEquals(execute.payeeMerchantId(), command.payeeMerchantId());
            assertEquals("input-preparation-expiry/" + execute.allocationId(), command.requestKey());
            assertEquals("INPUT_PREPARATION_EXPIRED", command.reasonCode());
            return proof;
        });
        var exactDeadline =
                execute.payableUntil().atZoneSameInstant(BusinessTime.zone()).toLocalDateTime();
        var result = operations(clock(exactDeadline))
                .recover(principal, "order", "missing-deadline", 4000, execute.choice());
        assertEquals(PaymentIntentRecovery.State.RESOLVED, result.state());
        assertEquals(proof, result.closed());
        assertEquals(execute.paymentId(), result.paymentId());
        assertEquals(
                result,
                operations(clock(exactDeadline.plusHours(1)))
                        .recover(principal, "order", "missing-deadline", 4000, execute.choice()));
        assertSame(original, saved.get("missing-deadline"));
        assertEquals(4000L, order.get().order().paymentReservedMinor());
        verify(payment, never()).accept(any());
        verify(payment, never()).prepareInput(any());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        verify(allocations, never()).attachInput(any(), any());
    }

    @Test
    void missingPreparationBeforeDeadlineRemainsHeldWithoutFencingOrRequiringNewPayerInput() {
        var principal = missingPreparation("still-preparing");
        var execute = commands.get(saved.get("still-preparing").allocation().paymentId());
        var result = operations(clock(NOW.plusSeconds(1)))
                .recover(principal, "order", "still-preparing", 4000, execute.choice());
        assertEquals(PaymentIntentRecovery.State.INPUT_REQUIRED, result.state());
        verify(closure, never()).close(any());
        assertEquals(4000L, order.get().order().paymentReservedMinor());
    }

    @Test
    void failureOrMissingProofFromDeadlineCloseNeverReleasesTheOriginalHold() {
        var principal = missingPreparation("failed-preparation");
        var original = saved.get("failed-preparation");
        var execute = commands.get(original.allocation().paymentId());
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(closure).close(any());
        assertThrows(
                CommonException.class,
                () -> operations(clock(NOW.plusHours(1)))
                        .recover(principal, "order", "failed-preparation", 4000, execute.choice()));
        doReturn(new PaymentCloseDTO(execute.paymentId(), execute.orderId(), 1L, true, null, null))
                .when(closure)
                .close(any());
        assertEquals(
                SNAPSHOT_INVALID,
                assertThrows(
                                CommonException.class,
                                () -> operations(clock(NOW.plusHours(1)))
                                        .recover(principal, "order", "failed-preparation", 4000, execute.choice()))
                        .getResultCode());
        assertSame(original, saved.get("failed-preparation"));
        assertEquals(4000L, order.get().order().paymentReservedMinor());
        verify(payment, never()).accept(any());
    }

    @Test
    void acceptanceWinningTheDeadlineRaceUsesAuthoritativePaymentRefreshAndNoAbsentPaymentProof() {
        var principal = missingPreparation("accepted-preparation");
        var execute =
                commands.get(saved.get("accepted-preparation").allocation().paymentId());
        when(closure.close(any()))
                .thenReturn(
                        new PaymentCloseDTO(execute.paymentId(), execute.orderId(), 1L, true, response(execute), null));
        var result = operations(clock(NOW.plusHours(1)))
                .recover(principal, "order", "accepted-preparation", 4000, execute.choice());
        assertEquals(PaymentIntentRecovery.State.RESOLVED, result.state());
        assertEquals(execute.paymentId(), result.paymentId());
        assertNull(result.closed());
        verify(payment, never()).accept(any());
    }

    @Test
    void lostInputPreparationReplyIsRecoveredByOriginalScopeWithoutRecreatingPayerInput() {
        var principal = new PaymentInitiationPrincipal(OWNER, "checkout/session", (stored, creating) -> {});
        var command = h5Command("lost-input", 4000, new H5SceneInteractionDTO("203.0.113.10", H5SceneType.WAP));
        when(payment.prepareInput(any())).thenThrow(new CommonException(DEPENDENCY_UNAVAILABLE));
        assertThrows(CommonException.class, () -> operations(clock(NOW)).start(principal, command));
        var original = saved.get("lost-input");
        var execute = commands.get(original.allocation().paymentId());
        var query = new PaymentInputLookupQuery(
                execute.paymentId(),
                execute.orderId(),
                execute.allocationId(),
                execute.payeeMerchantId(),
                execute.amountMinor(),
                execute.currency(),
                "lost-input",
                execute.choice());
        var input =
                new PaymentInputDTO("original-remote-input", "a".repeat(64), BusinessTime.external(NOW.plusMinutes(2)));
        when(payment.lookupInput(query)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new PaymentInputLookupDTO(true, input);
        });
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    StoredPaymentAllocation prepared = call.getArgument(1);
                    saved.put(prepared.allocation().actionKey(), prepared);
                    return null;
                })
                .when(allocations)
                .attachInput(any(), any());
        clearInvocations(payment, snapshots, allocations);
        var result =
                operations(clock(NOW.plusMinutes(1))).recover(principal, "order", "lost-input", 4000, command.choice());
        assertEquals(PaymentIntentRecovery.State.RESOLVED, result.state());
        assertEquals(execute.paymentId(), result.paymentId());
        assertEquals("original-remote-input", commands.get(execute.paymentId()).preparedInputRef());
        assertEquals(original.allocation(), saved.get("lost-input").allocation());
        assertEquals(4000, order.get().order().paymentReservedMinor());
        verify(payment).lookupInput(query);
        verify(payment, never()).prepareInput(any());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        verify(snapshots, never()).publish(anyString(), anyLong());
        verify(allocations).attachInput(eq(original), any());
    }

    @Test
    void malformedLookupOrRemoteFailureNeverFallsBackToPreparationOrNewPayment() {
        var principal = new PaymentInitiationPrincipal(OWNER, "checkout/session", (stored, creating) -> {});
        var command = h5Command("input", 4000, new H5SceneInteractionDTO("203.0.113.10", H5SceneType.WAP));
        when(payment.prepareInput(any())).thenThrow(new CommonException(DEPENDENCY_UNAVAILABLE));
        assertThrows(CommonException.class, () -> operations(clock(NOW)).start(principal, command));
        when(payment.lookupInput(any())).thenReturn(new PaymentInputLookupDTO(true, null));
        clearInvocations(payment, allocations);
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(
                                CommonException.class,
                                () -> operations(clock(NOW))
                                        .recover(principal, "order", "input", 4000, command.choice()))
                        .getResultCode());
        when(payment.lookupInput(any())).thenThrow(new CommonException(DEPENDENCY_UNAVAILABLE));
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(
                                CommonException.class,
                                () -> operations(clock(NOW))
                                        .recover(principal, "order", "input", 4000, command.choice()))
                        .getResultCode());
        verify(payment, never()).prepareInput(any());
        verify(payment, never()).accept(any());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        verify(allocations, never()).attachInput(any(), any());
    }

    PaymentInitiationPrincipal preparedCheckout(String key) {
        var principal = new PaymentInitiationPrincipal(OWNER, "checkout/session", (stored, creating) -> {});
        when(payment.prepareInput(any()))
                .thenReturn(new PaymentInputDTO("prepared", "a".repeat(64), BusinessTime.external(NOW.plusMinutes(2))));
        doAnswer(call -> {
                    StoredPaymentAllocation prepared = call.getArgument(1);
                    saved.put(prepared.allocation().actionKey(), prepared);
                    return null;
                })
                .when(allocations)
                .attachInput(any(), any());
        operations(clock(NOW))
                .start(principal, h5Command(key, 4000, new H5SceneInteractionDTO("203.0.113.10", H5SceneType.WAP)));
        return principal;
    }

    @Test
    void expiredNeverAcceptedInputReturnsTheOriginalProofWithoutReacceptingOrReleasingLocally() {
        var principal = preparedCheckout("expired");
        var original = saved.get("expired");
        var proof = new PaymentCloseDTO(original.allocation().paymentId(), "order", 1L, true, null, "expiry-proof");
        doReturn(new PaymentInputExpiryDTO(
                        original.allocation().paymentId(),
                        "order",
                        PaymentInputExpiryDisposition.EXPIRED_CLOSED,
                        proof))
                .when(payment)
                .expireInput(any());
        clearInvocations(payment, allocations);
        var result = operations(clock(NOW.plusMinutes(3)))
                .recover(
                        principal,
                        "order",
                        "expired",
                        4000,
                        new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5));
        assertEquals(proof, result.closed());
        assertEquals(PaymentIntentRecovery.State.RESOLVED, result.state());
        assertEquals(original.allocation().paymentId(), result.paymentId());
        assertSame(original, saved.get("expired"));
        assertEquals(4000, order.get().order().paymentReservedMinor());
        verify(payment, never()).accept(any());
        verify(payment, never()).prepareInput(any());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        var request = ArgumentCaptor.forClass(PaymentInputExpireCommand.class);
        verify(payment).expireInput(request.capture());
        assertEquals("prepared", request.getValue().inputRef());
        assertEquals("expired", request.getValue().inputKey());
        assertEquals(original.allocation().id(), request.getValue().allocationId());
    }

    @Test
    void anAlreadyAcceptedPaymentNeedsNoRepeatedAcceptanceAndAnInvalidExpiryProofCannotSucceed() {
        var principal = preparedCheckout("original");
        String paymentId = saved.get("original").allocation().paymentId();
        doReturn(new PaymentInputExpiryDTO(paymentId, "order", PaymentInputExpiryDisposition.PAYMENT_EXISTS, null))
                .when(payment)
                .expireInput(any());
        clearInvocations(payment);
        var result = operations(clock(NOW))
                .recover(
                        principal,
                        "order",
                        "original",
                        4000,
                        new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5));
        assertEquals(paymentId, result.paymentId());
        assertNull(result.closed());
        verify(payment, never()).accept(any());
        var invalid = new PaymentCloseDTO(paymentId, "order", 1L, false, null, "unfenced");
        doReturn(new PaymentInputExpiryDTO(paymentId, "order", PaymentInputExpiryDisposition.EXPIRED_CLOSED, invalid))
                .when(payment)
                .expireInput(any());
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(
                                CommonException.class,
                                () -> operations(clock(NOW))
                                        .recover(
                                                principal,
                                                "order",
                                                "original",
                                                4000,
                                                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5)))
                        .getResultCode());
        verify(payment, never()).accept(any());
    }

    @Test
    void legacyFullOnlyPendingOrderCannotAddToAnUnprotectedCollection() {
        order.set(order(AcquireOrderState.PENDING, UnpaidOrderAction.KEEP_PENDING, NOW.minusDays(2)));
        when(hashes.decodeAdmission(anyString(), anyString()))
                .thenReturn(admission(false, UnpaidOrderAction.KEEP_PENDING, 86400, H5_CHANNELS));
        assertSame(
                ORDER_NOT_PAYABLE,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(command("balance", 8000)))
                        .getResultCode());
        assertEquals(2000L, order.get().order().paidAmountMinor());
        assertEquals(0L, order.get().order().paymentReservedMinor());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        verifyNoInteractions(payment, recovery, snapshots);
    }

    @Test
    void legacyUnsafeTermsPermitOnlyOneFullChargeAndItsReplay() {
        order.set(order(AcquireOrderState.INIT, UnpaidOrderAction.KEEP_PENDING, NOW.plusMinutes(5)));
        when(hashes.decodeAdmission(anyString(), anyString()))
                .thenReturn(admission(false, UnpaidOrderAction.KEEP_PENDING, 86400, H5_CHANNELS));
        assertSame(
                ORDER_NOT_PAYABLE,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(command("split", 4000)))
                        .getResultCode());
        var full = command("full", 10000);
        var original = service(clock(NOW)).startPayment(full);
        assertEquals(
                original.paymentId(),
                service(clock(NOW.plusMinutes(1))).startPayment(full).paymentId());
        verify(allocations, times(1)).reserve(any(), any(), anyLong());
    }

    @Test
    void legacyCloseOrderRejectsSplitWhenRefundWindowEqualsMaximumWait() {
        when(hashes.decodeAdmission(anyString(), anyString()))
                .thenReturn(admission(false, UnpaidOrderAction.CLOSE, 3600, H5_CHANNELS));
        assertSame(
                ORDER_NOT_PAYABLE,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(command("split", 4000)))
                        .getResultCode());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        verifyNoInteractions(payment, recovery, snapshots);
    }

    @Test
    void boundedCollectionStillAllowsSplitPaymentsWithFullOnlyRefunds() {
        when(hashes.decodeAdmission(anyString(), anyString()))
                .thenReturn(admission(false, UnpaidOrderAction.CLOSE, 86400, H5_CHANNELS));
        service(clock(NOW)).startPayment(command("split", 4000));
        assertEquals(4000L, order.get().order().paymentReservedMinor());
    }

    @Test
    void shortCloseWindowRejectsOnlyNewReservations() {
        order.set(order(
                AcquireOrderState.INIT,
                UnpaidOrderAction.CLOSE,
                NOW.plusSeconds(ChannelPaymentWindow.MIN_START_SECONDS)));
        var first = command("original", 4000);
        var id = service(clock(NOW)).startPayment(first).paymentId();
        var late = service(clock(NOW.plusSeconds(1)));
        assertEquals(id, late.startPayment(first).paymentId());
        assertSame(
                ORDER_NOT_PAYABLE,
                assertThrows(CommonException.class, () -> late.startPayment(command("late", 6000)))
                        .getResultCode());
        assertEquals(4000L, order.get().order().paymentReservedMinor());
        verify(allocations, times(1)).reserve(any(), any(), anyLong());
    }

    @Test
    void keepPendingRenewalFreezesEachNewPaymentWithoutExtendingTheOrderOrReplay() {
        var originalDue = NOW.minusSeconds(1);
        order.set(order(AcquireOrderState.PENDING, UnpaidOrderAction.KEEP_PENDING, originalDue));
        when(hashes.decodeAdmission(anyString(), anyString()))
                .thenReturn(admission(true, UnpaidOrderAction.KEEP_PENDING, 86400, H5_CHANNELS));
        var first = command("continued", 3000);
        var paymentId = service(clock(NOW)).startPayment(first).paymentId();
        var original = commands.get(paymentId);
        assertEquals(BusinessTime.external(NOW.plusSeconds(600)), original.payableUntil());
        assertEquals(
                paymentId,
                service(clock(NOW.plusMinutes(1))).startPayment(first).paymentId());
        verify(payment, times(2)).accept(original);

        var second = service(clock(NOW.plusMinutes(2))).startPayment(command("another", 5000));
        assertEquals(
                BusinessTime.external(NOW.plusMinutes(12)),
                commands.get(second.paymentId()).payableUntil());
        assertEquals(originalDue, order.get().order().orderDueAt());
        assertEquals(2000L, order.get().order().paidAmountMinor());
        assertEquals(8000L, order.get().order().paymentReservedMinor());
        assertEquals(2, order.get().order().reservedPaymentCount());
    }

    @Test
    void inputlessH5AtDeadlineFencesOnlyTheOriginalPaymentAndReplaysTheProof() {
        var principal = new PaymentInitiationPrincipal(OWNER, "merchant/" + OWNER, (stored, creating) -> {});
        var command = command("unaccepted", 4000);
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(payment).accept(any());
        var due = NOW.plusSeconds(65);
        order.set(order(AcquireOrderState.INIT, UnpaidOrderAction.CLOSE, due));
        assertThrows(CommonException.class, () -> operations(clock(NOW)).start(principal, command));
        var original = saved.get("unaccepted").allocation();
        assertEquals(
                BusinessTime.external(due), commands.get(original.paymentId()).payableUntil());
        var proof = new PaymentCloseDTO(original.paymentId(), "order", 1L, true, null, "never-accepted");
        clearInvocations(payment);
        when(closure.close(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            PaymentCloseCommand close = call.getArgument(0);
            assertEquals(original.paymentId(), close.paymentId());
            assertEquals("payment-deadline/" + original.id(), close.requestKey());
            assertEquals("PAYMENT_EXPIRED", close.reasonCode());
            return proof;
        });
        for (var at : List.of(due, due.plusHours(1))) {
            var result = operations(clock(at)).recover(principal, "order", "unaccepted", 4000, command.choice());
            assertEquals(proof, result.closed());
        }
        verifyNoInteractions(payment);
        assertEquals(4000L, order.get().order().paymentReservedMinor());
        verify(allocations, times(1)).reserve(any(), any(), anyLong());
    }

    @Test
    void deadlineCrossedDuringAcceptanceRequiresAFencedProof() {
        var principal = new PaymentInitiationPrincipal(OWNER, "merchant/" + OWNER, (stored, creating) -> {});
        var command = command("late", 4000);
        doThrow(new CommonException(PAYMENT_EXPIRED)).when(payment).accept(any());
        assertThrows(CommonException.class, () -> operations(clock(NOW)).start(principal, command));
        var id = saved.get("late").allocation().paymentId();
        var proof = new PaymentCloseDTO(id, "order", 1L, true, null, "fenced");
        when(closure.close(any())).thenReturn(new PaymentCloseDTO(id, "order", 1L, false, null, "invalid"), proof);
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(
                                CommonException.class,
                                () -> operations(clock(NOW))
                                        .recover(principal, "order", "late", 4000, command.choice()))
                        .getResultCode());
        assertEquals(4000L, order.get().order().paymentReservedMinor());
        assertEquals(
                proof,
                operations(clock(NOW))
                        .recover(principal, "order", "late", 4000, command.choice())
                        .closed());
    }

    @Test
    void preparedPaymentAtDeadlineRefreshesAnExistingPaymentWithoutReacceptance() {
        var principal = preparedCheckout("attached");
        var execute = commands.get(saved.get("attached").allocation().paymentId());
        clearInvocations(payment);
        when(closure.close(any()))
                .thenReturn(new PaymentCloseDTO(execute.paymentId(), "order", 1L, true, response(execute), null));
        var result =
                operations(clock(NOW.plusHours(1))).recover(principal, "order", "attached", 4000, execute.choice());
        assertEquals(execute.paymentId(), result.paymentId());
        assertNull(result.closed());
        verifyNoInteractions(payment);
        assertEquals(4000L, order.get().order().paymentReservedMinor());
    }

    @Test
    void freezesWechatSubjectWithoutChangingTheMerchantOrderOnReplay() {
        var raw = "商品".repeat(25);
        var old = order.get();
        order.set(new StoredAcquireOrder(
                old.order(),
                old.merchantOrderNo(),
                raw,
                old.admission(),
                old.admittedAt(),
                old.callerScopeHash(),
                old.snapshotId(),
                old.admissionPayload(),
                old.payloadHash()));
        when(payment.prepareInput(any()))
                .thenReturn(new PaymentInputDTO(
                        "opaque-subject-input", "a".repeat(64), BusinessTime.external(NOW.plusMinutes(5))));
        doAnswer(call -> {
                    StoredPaymentAllocation prepared = call.getArgument(1);
                    saved.put(prepared.allocation().actionKey(), prepared);
                    return null;
                })
                .when(allocations)
                .attachInput(any(), any());
        var principal = new PaymentInitiationPrincipal(OWNER, "merchant/" + OWNER, (stored, creating) -> {});
        var command = h5Command("subject", 4000, new H5SceneInteractionDTO("203.0.113.10", H5SceneType.WAP));
        operations(clock(NOW)).start(principal, command);
        var frozen = commands.get(saved.get("subject").allocation().paymentId());
        assertEquals("商品".repeat(21), frozen.subject());
        assertEquals(raw, order.get().subject());
        clearInvocations(payment, allocations, codec);
        operations(clock(NOW.plusSeconds(1))).recover(principal, "order", "subject", 4000, command.choice());
        verify(payment).accept(frozen);
        verify(codec, never()).encode(any());
        verify(allocations, never()).reserve(any(), any(), anyLong());
    }

    @Test
    void originalInputlessH5RecoveryUsesItsExactDigestAndDoesNotWaitForAnInputThatNeverExisted() {
        var principal = new PaymentInitiationPrincipal(OWNER, "merchant/" + OWNER, (stored, creating) -> {});
        var command = h5Command("inputless", 4000, new NoInteractionDTO());
        operations(clock(NOW)).start(principal, command);
        var original = saved.get("inputless");
        var frozen = commands.get(original.allocation().paymentId());
        clearInvocations(payment, allocations, snapshots);
        var result = operations(clock(NOW)).recover(principal, "order", "inputless", 4000, command.choice());
        assertEquals(PaymentIntentRecovery.State.RESOLVED, result.state());
        assertEquals(frozen.paymentId(), result.paymentId());
        verify(payment).accept(frozen);
        verify(payment, never()).lookupInput(any());
        verify(payment, never()).expireInput(any());
        verify(payment, never()).prepareInput(any());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        assertSame(original, saved.get("inputless"));
        assertEquals(4000, order.get().order().paymentReservedMinor());
    }

    @Test
    void aReferenceCannotBeAddedToAnIntentWhoseOriginalDigestCommittedNoInput() {
        var principal = new PaymentInitiationPrincipal(OWNER, "merchant/" + OWNER, (stored, creating) -> {});
        var command = h5Command("inputless", 4000, new NoInteractionDTO());
        operations(clock(NOW)).start(principal, command);
        var paymentId = saved.get("inputless").allocation().paymentId();
        commands.put(
                paymentId,
                context.getBean(PaymentInitiationConverter.class)
                        .withPreparedInput(commands.get(paymentId), "invented-input"));
        clearInvocations(payment);
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(
                                CommonException.class,
                                () -> operations(clock(NOW))
                                        .recover(principal, "order", "inputless", 4000, command.choice()))
                        .getResultCode());
        verify(payment, never()).accept(any());
        verify(payment, never()).lookupInput(any());
    }

    @Test
    void recoveryRejectsChangedAmountChoiceAndAnAllocationReturnedFromAnotherScope() {
        var principal = new PaymentInitiationPrincipal(OWNER, "checkout/session", (stored, creating) -> {});
        var command = h5Command("original", 4000, new NoInteractionDTO());
        operations(clock(NOW)).start(principal, command);
        clearInvocations(payment);
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(
                                CommonException.class,
                                () -> operations(clock(NOW))
                                        .recover(principal, "order", "original", 4001, command.choice()))
                        .getResultCode());
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(
                                CommonException.class,
                                () -> operations(clock(NOW))
                                        .recover(
                                                principal,
                                                "order",
                                                "original",
                                                4000,
                                                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5)))
                        .getResultCode());
        var other = new PaymentInitiationPrincipal(OWNER, "checkout/other", (stored, creating) -> {});
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(
                                CommonException.class,
                                () -> operations(clock(NOW))
                                        .recover(other, "order", "original", 4000, command.choice()))
                        .getResultCode());
        verify(payment, never()).accept(any());
        verify(payment, never()).prepareInput(any());
    }

    @Test
    void releasedUnacceptedIntentIsResolvedForOutcomeConvergenceWithoutReacceptance() {
        var principal = new PaymentInitiationPrincipal(OWNER, "checkout/session", (stored, creating) -> {});
        var command = h5Command("original", 4000, new NoInteractionDTO());
        operations(clock(NOW)).start(principal, command);
        var old = saved.get("original");
        var a = old.allocation();
        var released = new OrderPaymentAllocation(
                a.id(),
                a.orderId(),
                a.paymentId(),
                a.actorScope(),
                a.actionKey(),
                a.requestDigest(),
                a.amount(),
                AllocationState.RELEASED,
                0L);
        saved.put(
                "original",
                new StoredPaymentAllocation(
                        released, old.callerScopeHash(), old.intentPayload(), old.payloadHash(), 1L));
        clearInvocations(payment);
        var result = operations(clock(NOW)).recover(principal, "order", "original", 4000, command.choice());
        assertEquals(PaymentIntentRecovery.State.RESOLVED, result.state());
        assertEquals(a.paymentId(), result.paymentId());
        verify(payment, never()).accept(any());
        verify(payment, never()).prepareInput(any());
    }

    @Test
    void h5RejectsChannelIdentityInteractionBeforeAnyWrites() {
        var unsupported = h5Command(
                "h5",
                4000,
                new ChannelIdentityInteractionDTO(PaymentBrand.WECHAT, "openid", "wx-app", PayerIdentityType.OPEN_ID));

        assertSame(
                INVALID_ARGUMENT,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(unsupported))
                        .getResultCode());

        verifyNoInteractions(orders, allocations, payment);
        assertTrue(saved.isEmpty());
    }

    @Test
    void changingH5InteractionKindForSameActionConflictsBeforeAnySecondWrite() {
        service(clock(NOW)).startPayment(command("one", 4000));
        clearInvocations(payment, allocations);

        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(
                                CommonException.class,
                                () -> service(clock(NOW))
                                        .startPayment(new PaymentStartCommand(
                                                "order",
                                                "one",
                                                4000,
                                                command("one", 4000).choice(),
                                                new H5SceneInteractionDTO("203.0.113.10", H5SceneType.WAP))))
                        .getResultCode());

        verify(allocations, never()).reserve(any(), any(), anyLong());
        verify(allocations, never()).attachInput(any(), any());
        verify(payment, never()).prepareInput(any());
        verify(payment, never()).accept(any());
        assertEquals(1, saved.size());
    }

    private static final List<PaymentBrand> H5_CHANNELS = List.of(PaymentBrand.WECHAT, PaymentBrand.ALIPAY);

    @Test
    void wechatH5RequiresSceneBeforeReservation() {
        var missing = new PaymentStartCommand(
                "order", "missing", 4000, new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5), null);
        assertSame(
                INVALID_ARGUMENT,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(missing))
                        .getResultCode());
        var invalid = h5Command("invalid", 4000, new H5SceneInteractionDTO("invalid", H5SceneType.WAP));
        assertSame(
                INVALID_ARGUMENT,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(invalid))
                        .getResultCode());
        verify(allocations, never()).reserve(any(), any(), anyLong());
        verifyNoInteractions(payment);
    }

    PaymentStartCommand command(String key, long amount) {
        return new PaymentStartCommand(
                "order", key, amount, new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5), null);
    }

    PaymentStartCommand h5Command(String key, long amount, PaymentInteractionDTO interaction) {
        var channel = interaction instanceof NoInteractionDTO ? PaymentBrand.ALIPAY : PaymentBrand.WECHAT;
        return new PaymentStartCommand(
                "order", key, amount, new PaymentChoiceDTO(channel, PaymentMethod.H5), interaction);
    }

    PaymentExecutionDTO response(PaymentAcceptanceRequest value) {
        return new PaymentExecutionDTO(
                value.paymentId(),
                value.orderId(),
                value.allocationId(),
                value.amountMinor(),
                value.currency(),
                PaymentState.INIT,
                null,
                null,
                null,
                0,
                BusinessTime.external(NOW));
    }

    @AfterEach
    void close() {
        context.close();
        validation.close();
    }

    @Test
    void commitsAmountHoldBeforeSubmittingTheFrozenOriginalTerms() {
        var result = service(clock(NOW)).startPayment(command("one", 4000));
        assertEquals(4000, order.get().order().paymentReservedMinor());
        assertEquals(0, order.get().order().paidAmountMinor());
        assertEquals(1, order.get().order().reservedPaymentCount());
        assertEquals(AcquireOrderState.PENDING, order.get().order().state());
        var allocation = saved.get("one");
        assertEquals(AllocationState.HELD, allocation.allocation().state());
        assertEquals(allocation.allocation().paymentId(), result.paymentId());
        var frozen = commands.get(result.paymentId());
        assertEquals(
                admission(true, UnpaidOrderAction.CLOSE, 86400, H5_CHANNELS).terms(),
                frozen.admittedTerms().terms());
        assertEquals(10000, frozen.admittedTerms().orderAmountMinor());
        assertNull(frozen.preparedInputRef());
        verify(snapshots).publish("order", order.get().order().version());
    }

    @Test
    void remoteAcceptanceRunsOnlyAfterTheLocalHoldCommits() {
        var transactionActive = new AtomicBoolean(true);
        var commitsBeforeCall = new AtomicInteger(-1);
        doAnswer(c -> {
                    transactionActive.set(TransactionSynchronizationManager.isActualTransactionActive());
                    commitsBeforeCall.set(tx.commits);
                    return response(c.getArgument(0));
                })
                .when(payment)
                .accept(any());

        service(clock(NOW)).startPayment(command("boundary", 4000));

        assertFalse(transactionActive.get());
        assertEquals(1, commitsBeforeCall.get());
    }

    @Test
    void aLostRemoteReplyRetainsTheHoldAndRetryUsesExactlyTheSamePaymentAndTerms() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(payment).accept(any());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(command("one", 4000)))
                        .getResultCode());
        var original = saved.get("one");
        var frozen = commands.get(original.allocation().paymentId());
        doReturn(response(frozen)).when(payment).accept(any());
        var result = service(clock(NOW.plusHours(1))).startPayment(command("one", 4000));
        assertEquals(frozen.paymentId(), result.paymentId());
        assertSame(original, saved.get("one"));
        assertEquals(4000, order.get().order().paymentReservedMinor());
        verify(allocations, times(1)).reserve(any(), any(), anyLong());
        verify(payment, times(2)).accept(frozen);
        verify(snapshots, times(1)).publish(eq("order"), anyLong());
    }

    @Test
    void changedAmountForTheSameActionConflictsBeforeAnySecondSubmission() {
        service(clock(NOW)).startPayment(command("one", 4000));
        clearInvocations(payment);
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(command("one", 5000)))
                        .getResultCode());
        verify(payment, never()).accept(any());
        assertEquals(4000, order.get().order().paymentReservedMinor());
    }

    @Test
    void separateActionsShareTheOrderAvailableAmountAndCannotOverReserve() {
        service(clock(NOW)).startPayment(command("one", 4000));
        assertSame(
                AMOUNT_EXCEEDED,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(command("too-much", 6001)))
                        .getResultCode());
        assertEquals(1, saved.size());
        service(clock(NOW)).startPayment(command("two", 6000));
        assertEquals(10000, order.get().order().paymentReservedMinor());
        assertEquals(2, order.get().order().reservedPaymentCount());
        assertEquals(0, order.get().order().paidAmountMinor());
    }

    @Test
    void malformedRemoteResultDoesNotReleaseTheCommittedHold() {
        doReturn(new PaymentExecutionDTO(
                        "foreign",
                        "order",
                        "foreign",
                        4000,
                        "CNY",
                        PaymentState.INIT,
                        null,
                        null,
                        null,
                        0,
                        BusinessTime.external(NOW)))
                .when(payment)
                .accept(any());
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(command("one", 4000)))
                        .getResultCode());
        assertEquals(4000, order.get().order().paymentReservedMinor());
        assertEquals(1, saved.size());
    }

    @Test
    void deadlinePreventsANewActionButDoesNotPreventExistingActionRecovery() {
        service(clock(NOW)).startPayment(command("one", 4000));
        service(clock(NOW.plusHours(1))).startPayment(command("one", 4000));
        assertSame(
                ORDER_NOT_PAYABLE,
                assertThrows(
                                CommonException.class,
                                () -> service(clock(NOW.plusHours(1))).startPayment(command("new", 1000)))
                        .getResultCode());
        assertEquals(1, saved.size());
    }

    @Test
    void releasedActionOnlyQueriesItsOriginalPaymentAndNeverCreatesAnotherHold() {
        service(clock(NOW)).startPayment(command("one", 4000));
        var held = saved.get("one");
        var value = held.allocation();
        var released = new OrderPaymentAllocation(
                value.id(),
                value.orderId(),
                value.paymentId(),
                value.actorScope(),
                value.actionKey(),
                value.requestDigest(),
                value.amount(),
                AllocationState.RELEASED,
                1);
        saved.put(
                "one",
                new StoredPaymentAllocation(
                        released, held.callerScopeHash(), held.intentPayload(), held.payloadHash(), 1));
        when(payment.detail(value.paymentId())).thenReturn(response(commands.get(value.paymentId())));
        clearInvocations(payment, allocations);
        assertEquals(
                value.paymentId(),
                service(clock(NOW)).startPayment(command("one", 4000)).paymentId());
        verify(payment).detail(value.paymentId());
        verify(payment, never()).accept(any());
        verify(allocations, never()).reserve(any(), any(), anyLong());
    }

    @Test
    void callerWithoutPermissionCannotReadOrReserveAnOrder() {
        actor.set(new AcquireActor(OWNER, Set.of()));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(command("one", 4000)))
                        .getResultCode());
        verifyNoInteractions(orders, allocations, payment);
    }

    @Test
    void anotherOwnerIsRejectedBeforeHoldingMoney() {
        actor.set(new AcquireActor("b".repeat(64), Set.of("pay:acquire:payment:start")));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(command("one", 4000)))
                        .getResultCode());
        verifyNoInteractions(allocations);
    }

    @Test
    void channelOutsideTheOriginalCapabilitiesCannotCreateAnAllocation() {
        when(hashes.decodeAdmission(anyString(), anyString())).thenReturn(admission());
        var unsupported = new PaymentStartCommand(
                "order", "one", 1000, new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5), null);
        assertSame(
                UNSUPPORTED_CAPABILITY,
                assertThrows(CommonException.class, () -> service(clock(NOW)).startPayment(unsupported))
                        .getResultCode());
        assertTrue(saved.isEmpty());
    }

    @Test
    void anOuterTransactionCannotWrapTheRemoteSubmission() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(
                                    CommonException.class,
                                    () -> service(clock(NOW)).startPayment(command("one", 4000)))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(orders, allocations, payment);
    }
}
