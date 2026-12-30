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

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ADMISSION_EXPIRED;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.CONTRACT_NOT_ADMITTING;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ORDER_NOT_PAYABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SESSION_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.converter.AcquireOrderConverter;
import io.github.loadup.acquire.app.converter.CheckoutConverter;
import io.github.loadup.acquire.app.port.AcquireWriteConflictException;
import io.github.loadup.acquire.app.port.CheckoutPresentation;
import io.github.loadup.acquire.app.port.CheckoutTokens;
import io.github.loadup.acquire.app.port.OrderAdmissionClient;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.app.security.AcquireActor;
import io.github.loadup.acquire.client.command.AcquireOrderCreateCommand;
import io.github.loadup.acquire.client.command.CheckoutCreateCommand;
import io.github.loadup.acquire.client.command.DirectPayRecoverCommand;
import io.github.loadup.acquire.client.enums.CheckoutSessionState;
import io.github.loadup.acquire.client.enums.PaymentInteractionKind;
import io.github.loadup.acquire.client.error.AcquireResultCodeEnum;
import io.github.loadup.acquire.domain.gateway.CheckoutSessionGateway;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.model.CheckoutSession;
import io.github.loadup.acquire.domain.model.FeeState;
import io.github.loadup.acquire.domain.model.OrderCreateIntent;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.acquire.domain.model.StoredCheckoutSession;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.commercial.admission.AdmissionDecision;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionAuthorizeCommand;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionDTO;
import io.github.loadup.contracts.commercial.terms.AcquiringTermsDTO;
import io.github.loadup.contracts.commercial.terms.ChannelCapabilityDTO;
import io.github.loadup.contracts.commercial.terms.CheckoutTermsDTO;
import io.github.loadup.contracts.commercial.terms.FeeRefundPolicy;
import io.github.loadup.contracts.commercial.terms.FeeTermsDTO;
import io.github.loadup.contracts.commercial.terms.LimitPolicyRefDTO;
import io.github.loadup.contracts.commercial.terms.NotificationTermsDTO;
import io.github.loadup.contracts.commercial.terms.OrderTermsDTO;
import io.github.loadup.contracts.commercial.terms.PaymentTermsDTO;
import io.github.loadup.contracts.commercial.terms.RefundAllocationPolicy;
import io.github.loadup.contracts.commercial.terms.RefundAmountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundCountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundTermsDTO;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class OrderCreationServiceTest {
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(AcquireOrderConverter.class.getPackageName());
    final OrderCreationGateway store = mock(OrderCreationGateway.class);
    final OrderSnapshotEvents snapshots = mock(OrderSnapshotEvents.class);
    final OrderAdmissionClient product = mock(OrderAdmissionClient.class);
    final OrderCreationCodec codec = mock(OrderCreationCodec.class);
    final CheckoutSessionGateway sessions = mock(CheckoutSessionGateway.class);
    final CheckoutTokens tokens = mock(CheckoutTokens.class);
    final CheckoutPresentation presentation = mock(CheckoutPresentation.class);
    final AtomicReference<StoredCheckoutSession> session = new AtomicReference<>();
    final AtomicReference<OrderCreateIntent> intent = new AtomicReference<>();
    final AtomicReference<StoredAcquireOrder> order = new AtomicReference<>();
    final AtomicReference<AcquireActor> actor = new AtomicReference<>(
            new AcquireActor("b".repeat(64), Set.of("pay:acquire:create", "pay:acquire:read", "pay:acquire:checkout")));
    final LocalDateTime now = LocalDateTime.of(2026, 10, 21, 12, 0);
    final UnitTransactions manager = new UnitTransactions();
    final OrderDeadlineTasks deadlineTasks = mock(OrderDeadlineTasks.class);
    final AtomicInteger sequence = new AtomicInteger();
    final OrderCreationService service = new OrderCreationService(
            actor::get,
            store,
            product,
            codec,
            context.getBean(AcquireOrderConverter.class),
            new OrderCreationTransactions(manager),
            new CheckoutSessionOperations(
                    sessions,
                    codec,
                    tokens,
                    presentation,
                    context.getBean(AcquireOrderConverter.class),
                    context.getBean(CheckoutConverter.class),
                    () -> "renewed-" + sequence.incrementAndGet(),
                    Clock.fixed(now.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone())),
            () -> "id-" + sequence.incrementAndGet(),
            validation.getValidator(),
            Clock.fixed(now.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone()),
            snapshots,
            deadlineTasks);
    final AcquireOrderCreateCommand command =
            new AcquireOrderCreateCommand("merchant", "M001", "scope", 10000, "CNY", "test order", null, null);

    final CheckoutCreateCommand checkout =
            new CheckoutCreateCommand("merchant", "M001", "scope", 10000, "CNY", "test order", null, null, null);

    DirectPayRecoverCommand direct() {
        return direct(PaymentInteractionKind.H5_SCENE);
    }

    DirectPayRecoverCommand direct(PaymentInteractionKind kind) {
        return new DirectPayRecoverCommand(
                "merchant",
                "M001",
                "scope",
                10000L,
                "CNY",
                "test order",
                null,
                "first-action",
                4000L,
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
                kind,
                null);
    }

    @Test
    void deadlineTaskFailureRollsBackMaterializationWithoutPublishingTheOrder() {
        var failure = new CommonException(AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE);
        Mockito.doThrow(failure).when(deadlineTasks).register(any(), anyLong());
        assertSame(failure, assertThrows(CommonException.class, () -> service.create(command)));
        assertTrue(manager.rollbacks > 0);
        verifyNoInteractions(snapshots);
    }

    @BeforeEach
    void setup() {
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertEquals(order.get().order(), c.getArgument(0));
                    assertEquals(1L, (long) c.getArgument(1));
                    return null;
                })
                .when(deadlineTasks)
                .register(any(), anyLong());
        when(codec.directPayDigest(anyString(), any())).thenReturn("d".repeat(64));
        when(codec.encodeDirectPay(any())).thenReturn("direct-metadata");
        when(codec.decodeDirectPay(any())).thenReturn(direct());
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertFalse(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
                    assertEquals(order.get().order().id(), c.getArgument(0));
                    assertEquals(order.get().order().version(), (long) c.getArgument(1));
                    return null;
                })
                .when(snapshots)
                .publish(anyString(), anyLong());
        when(codec.checkoutDigest(anyString(), any())).thenReturn("a".repeat(64));
        when(codec.encodeCheckout(any())).thenReturn("checkout-json");
        when(codec.decodeCheckout(any())).thenReturn(checkout);
        when(codec.decodeAdmission(anyString(), anyString()))
                .thenAnswer(c -> admitted(
                        context.getBean(AcquireOrderConverter.class).toAdmissionCommand(intent.get(), command)));
        when(tokens.keyRef()).thenReturn("checkout");
        when(tokens.activeKeyVersion()).thenReturn("v1");
        when(tokens.nonce()).thenReturn("d".repeat(64));
        when(tokens.issue(any(), anyString(), anyString(), anyString()))
                .thenAnswer(c -> ((CheckoutSession) c.getArgument(0)).id() + "." + "A".repeat(43));
        when(tokens.hash(anyString())).thenReturn("e".repeat(64));
        when(tokens.matches(anyString(), any())).thenReturn(true);
        when(presentation.allowedOrigin()).thenReturn("https://pay.example");
        when(presentation.url(anyString(), anyString()))
                .thenAnswer(c -> "https://pay.example/checkout#token=" + c.getArgument(1));
        when(sessions.find(anyString())).thenAnswer(c -> Optional.ofNullable(session.get()));
        doAnswer(c -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertNotNull(order.get());
                    assertEquals("INIT", intent.get().state());
                    session.set(c.getArgument(0));
                    return null;
                })
                .when(sessions)
                .insert(any());
        when(codec.requestDigest(anyString(), any())).thenReturn("a".repeat(64));
        when(codec.encodeIntent(any())).thenReturn("intent-json");
        when(codec.decodeIntent(any())).thenReturn(command);
        when(codec.encodeAdmission(any())).thenReturn("admission-json");
        when(codec.checksum(anyString())).thenReturn("c".repeat(64));
        when(codec.encodeFee(any())).thenReturn("fee-json");
        when(store.findIntent(anyString(), anyString())).thenAnswer(call -> Optional.ofNullable(intent.get()));
        when(store.lockIntent(anyString())).thenAnswer(call -> intent.get());
        when(store.findOrder(anyString())).thenAnswer(call -> Optional.ofNullable(order.get()));
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    intent.set(call.getArgument(0));
                    return null;
                })
                .when(store)
                .insertIntent(any());
        doAnswer(call -> {
                    intent.set(call.getArgument(0));
                    return null;
                })
                .when(store)
                .updateIntent(any(), anyLong());
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    order.set(call.getArgument(0));
                    return null;
                })
                .when(store)
                .insertOrder(any(), any(), anyString());
        when(product.authorize(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(1, manager.commits);
            return admitted(call.getArgument(0));
        });
    }

    @Test
    void directPayFreezesItsEntryAndFirstActionAndCannotReuseAnOrderEntry() {
        var created = service.createDirectPay(direct());
        assertEquals("DIRECT_PAY", intent.get().entryMode());
        assertNull(intent.get().initialSessionId());
        assertEquals("COMPLETED", intent.get().state());
        assertEquals(created.orderId(), service.resumeDirectPay(direct()).orderId());
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.create(command))
                        .getResultCode());
        var changed = new DirectPayRecoverCommand(
                "merchant",
                "M001",
                "scope",
                10000L,
                "CNY",
                "test order",
                null,
                "changed-first-action",
                4000L,
                direct().choice(),
                direct().interactionKind(),
                null);
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.createDirectPay(changed))
                        .getResultCode());
        verify(store, times(1)).insertIntent(any());
        verify(store, times(1)).insertOrder(any(), any(), anyString());
        verifyNoInteractions(sessions);
    }

    @Test
    void missingWechatSceneDoesNotConsumeTheMerchantOrderNumber() {
        assertSame(
                AcquireResultCodeEnum.INVALID_ARGUMENT,
                assertThrows(CommonException.class, () -> service.createDirectPay(direct(PaymentInteractionKind.NONE)))
                        .getResultCode());
        assertEquals(0, sequence.get());
        verify(store, never()).insertIntent(any());
        verifyNoInteractions(product, sessions);
    }

    @Test
    void directPayResumeWithoutA0NeverAllocatesAnOrderOrCallsAdmission() {
        assertSame(
                AcquireResultCodeEnum.NOT_FOUND,
                assertThrows(CommonException.class, () -> service.resumeDirectPay(direct()))
                        .getResultCode());
        assertEquals(0, sequence.get());
        verify(store, never()).insertIntent(any());
        verify(store, never()).insertOrder(any(), any(), anyString());
        verifyNoInteractions(product, sessions);
    }

    @Test
    void aLostDirectPayAdmissionReplyResumesTheOriginalReservedOrderIdentity() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(product).authorize(any());
        assertThrows(CommonException.class, () -> service.createDirectPay(direct()));
        var original = intent.get();
        assertEquals("INIT", original.state());
        doAnswer(call -> admitted(call.getArgument(0))).when(product).authorize(any());
        var resumed = service.resumeDirectPay(direct());
        assertEquals(original.orderId(), resumed.orderId());
        assertEquals(original.id(), intent.get().id());
        assertEquals("COMPLETED", intent.get().state());
        verify(store, times(1)).insertIntent(any());
        verify(store, times(1)).insertOrder(any(), any(), anyString());
        verifyNoInteractions(sessions);
    }

    @AfterEach
    void close() {
        context.close();
        validation.close();
    }

    OrderAdmissionDTO admitted(OrderAdmissionAuthorizeCommand cmd) {
        return new OrderAdmissionDTO(
                "admission",
                cmd.orderId(),
                "merchant",
                AdmissionDecision.ADMITTED,
                "ALLOW",
                cmd.requestDigest(),
                "contract",
                1,
                1L,
                "snapshot",
                "d".repeat(64),
                BusinessTime.external(now),
                BusinessTime.external(now.plusMinutes(5)),
                terms());
    }

    private PaymentTermsDTO paymentTerms = new PaymentTermsDTO(1, 100000, null, true);

    @Test
    void impossibleTotalCommitsRejectionBeforeCheckoutSessionCreation() {
        paymentTerms = new PaymentTermsDTO(1, 4900, 2, true);
        assertSame(
                ORDER_NOT_PAYABLE,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        assertEquals("REJECTED", intent.get().state());
        assertNull(order.get());
        verifyNoInteractions(sessions);
    }

    @Test
    void frozenDirectPaymentMustLeaveAPayableBalanceEvenOnReplay() {
        paymentTerms = new PaymentTermsDTO(1, 5500, 2, false);
        assertSame(
                ORDER_NOT_PAYABLE,
                assertThrows(CommonException.class, () -> service.createDirectPay(direct()))
                        .getResultCode());
        assertEquals("REJECTED", intent.get().state());
        assertNull(order.get());
        clearInvocations(product);
        assertSame(
                ORDER_NOT_PAYABLE,
                assertThrows(CommonException.class, () -> service.resumeDirectPay(direct()))
                        .getResultCode());
        verifyNoInteractions(product);
    }

    AcquiringTermsDTO terms() {
        return new AcquiringTermsDTO(
                2,
                "scope",
                new CheckoutTermsDTO(false, false, "DEFAULT", List.of()),
                new OrderTermsDTO(600, 3600, UnpaidOrderAction.CLOSE, false, 0, 300),
                paymentTerms,
                new FeeTermsDTO(new BigDecimal("0.003"), 0, RoundingMode.HALF_UP, 0, null, FeeRefundPolicy.NO_RETURN),
                new RefundTermsDTO(true, true, 86400, RefundAllocationPolicy.FIFO),
                new NotificationTermsDTO(false, null, null, 1000, 1, BigDecimal.valueOf(2), 60, 5, 3600),
                new LimitPolicyRefDTO(
                        "policy",
                        1,
                        "e".repeat(64),
                        false,
                        null,
                        RefundAmountRestorePolicy.NO_RESTORE,
                        RefundCountRestorePolicy.NO_RESTORE),
                List.of(new ChannelCapabilityDTO(PaymentBrand.WECHAT, AccessMode.DIRECT, Set.of(PaymentMethod.H5))),
                "routing-v1",
                "return-v1",
                null,
                null,
                null,
                null,
                null);
    }

    @Test
    void commitsA0BeforeNetworkAndMaterializesInitOrderSnapshotAndOneTotalFeeInA1() {
        var dto = service.create(command);
        assertEquals(intent.get().orderId(), dto.orderId());
        assertEquals("INIT", dto.state().name());
        assertEquals(10000, dto.outstandingAmountMinor());
        assertEquals(0, dto.paidAmountMinor());
        assertEquals(now.plusMinutes(10), BusinessTime.local(dto.orderDueAt()));
        assertEquals(2, manager.commits);
        verify(store)
                .insertOrder(
                        any(),
                        argThat(fee -> fee.baseAmount().getCent() == 10000
                                && fee.feeAmount().getCent() == 30
                                && fee.state() == FeeState.INIT),
                        eq("fee-json"));
        verify(snapshots).publish(dto.orderId(), order.get().order().version());
    }

    @Test
    void completedRetryAndDetailDoNotConsultCurrentContractOrRecalculateFee() {
        var first = service.create(command);
        clearInvocations(product, store);
        var replay = service.create(command);
        var read = service.detail(new IdQuery(first.orderId()));
        assertEquals(first, replay);
        assertEquals(first, read);
        verifyNoInteractions(product);
        verify(store, never()).insertOrder(any(), any(), anyString());
        verify(snapshots, times(1)).publish(eq(first.orderId()), anyLong());
    }

    @Test
    void snapshotFailureRollsBackMaterializationWhileKeepingTheCommittedOriginalIntent() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(snapshots).publish(anyString(), anyLong());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> service.create(command))
                        .getResultCode());
        assertEquals(1, manager.commits);
        assertEquals(1, manager.rollbacks);
        // The unit transaction manager proves boundary propagation, not real database rollback.
    }

    @Test
    void dependencyFailureLeavesTheCommittedOriginalIntentAndOrderIdAvailableForRetry() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(product).authorize(any());
        assertThrows(CommonException.class, () -> service.create(command));
        var original = intent.get();
        assertEquals("INIT", original.state());
        assertNull(order.get());
        doAnswer(call -> admitted(call.getArgument(0))).when(product).authorize(any());
        assertEquals(original.orderId(), service.create(command).orderId());
        verify(store, times(1)).insertIntent(any());
    }

    @Test
    void deniedDecisionCommitsAStableRejectionAndDoesNotBecomeAnOrderOnRetry() {
        doAnswer(call -> new OrderAdmissionDTO(
                        "admission",
                        intent.get().orderId(),
                        "merchant",
                        AdmissionDecision.DENIED,
                        "CONTRACT_NOT_ADMISSIBLE",
                        "a".repeat(64),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null))
                .when(product)
                .authorize(any());
        assertSame(
                CONTRACT_NOT_ADMITTING,
                assertThrows(CommonException.class, () -> service.create(command))
                        .getResultCode());
        assertEquals("REJECTED", intent.get().state());
        assertEquals(2, manager.commits);
        assertNull(order.get());
        clearInvocations(product);
        assertSame(
                CONTRACT_NOT_ADMITTING,
                assertThrows(CommonException.class, () -> service.create(command))
                        .getResultCode());
        verifyNoInteractions(product);
    }

    @Test
    void materializationAtTheExactCutoffCommitsExpiryWithoutCreatingOrderOrFee() {
        doAnswer(call -> {
                    var original = admitted(call.getArgument(0));
                    return new OrderAdmissionDTO(
                            original.admissionId(),
                            original.orderId(),
                            original.payeeMerchantId(),
                            original.decision(),
                            original.reasonCode(),
                            original.requestDigest(),
                            original.contractId(),
                            1,
                            1L,
                            original.snapshotHash(),
                            original.compiledTermsHash(),
                            BusinessTime.external(now.minusMinutes(5)),
                            BusinessTime.external(now),
                            original.terms());
                })
                .when(product)
                .authorize(any());
        assertSame(
                ADMISSION_EXPIRED,
                assertThrows(CommonException.class, () -> service.create(command))
                        .getResultCode());
        assertEquals("EXPIRED", intent.get().state());
        assertEquals(2, manager.commits);
        assertNull(order.get());
        verify(store, never()).insertOrder(any(), any(), anyString());
    }

    @Test
    void changedPayloadOnTheSameMerchantOrderIsRejectedBeforeAnotherProductCall() {
        service.create(command);
        clearInvocations(product);
        var changed =
                new AcquireOrderCreateCommand("merchant", "M001", "scope", 20000, "CNY", "test order", null, null);
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.create(changed))
                        .getResultCode());
        verifyNoInteractions(product);
    }

    @Test
    void anotherSignedPrincipalCannotReuseTheIntentOrReadItsOrder() {
        var dto = service.create(command);
        clearInvocations(product);
        actor.set(new AcquireActor("c".repeat(64), Set.of("pay:acquire:create", "pay:acquire:read")));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.create(command))
                        .getResultCode());
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.detail(new IdQuery(dto.orderId())))
                        .getResultCode());
        verifyNoInteractions(product);
    }

    @Test
    void aMismatchedAdmissionCannotMaterializeTheOrder() {
        doAnswer(call -> admitted(new OrderAdmissionAuthorizeCommand(
                        "wrong-order", "merchant", "scope", "a".repeat(64), 10000, "CNY", null, null)))
                .when(product)
                .authorize(any());
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.create(command))
                        .getResultCode());
        assertEquals("INIT", intent.get().state());
        verify(store, never()).insertOrder(any(), any(), anyString());
    }

    @Test
    void rejectsAnOuterTransactionBeforeAnyPersistentIntentOrNetworkCall() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> service.create(command))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(store, product);
    }

    @Test
    void aCompetingA0InsertIsRereadAfterRollbackWithTheWinningOrderId() {
        doAnswer(call -> {
                    intent.set(call.getArgument(0));
                    throw new AcquireWriteConflictException("synthetic competing insert");
                })
                .when(store)
                .insertIntent(any());
        var result = service.create(command);
        assertEquals(result.orderId(), intent.get().orderId());
        assertEquals(1, manager.rollbacks);
        verify(store, times(1)).insertIntent(any());
    }

    @Test
    void checkoutCommitsOrderFeeAndOriginalSessionBeforeCompletingTheIntent() {
        var dto = service.checkout(checkout);
        assertEquals("CHECKOUT", intent.get().entryMode());
        assertEquals(intent.get().initialSessionId(), dto.sessionId());
        assertEquals(order.get().order().id(), session.get().session().orderId());
        assertEquals(CheckoutSessionState.ACTIVE, session.get().session().state());
        assertEquals(
                Set.of("ORDER_SUMMARY", "PAYMENT_START", "PAYMENT_PROGRESS"),
                session.get().scope().permissions());
        assertEquals(2, manager.commits);
        var calls = inOrder(store, sessions);
        calls.verify(store).insertOrder(any(), any(), anyString());
        calls.verify(sessions).insert(any());
        calls.verify(store).updateIntent(argThat(i -> "COMPLETED".equals(i.state())), eq(0L));
    }

    @Test
    void checkoutReplayReturnsTheExactOriginalCapabilityWithoutAnotherAdmissionOrInsert() {
        var first = service.checkout(checkout);
        var initial = session.get();
        when(tokens.activeKeyVersion()).thenReturn("v2");
        clearInvocations(store, sessions, product);
        assertEquals(first, service.checkout(checkout));
        assertSame(initial, session.get());
        verifyNoInteractions(product);
        verify(store, never()).insertOrder(any(), any(), anyString());
        verify(sessions, never()).insert(any());
    }

    @Test
    void aMerchantOrderNumberCannotSwitchBetweenOrdinaryAndCheckoutEntryPoints() {
        service.create(command);
        clearInvocations(product);
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        verifyNoInteractions(product, sessions);
    }

    @Test
    void checkoutCannotSwitchBackToOrdinaryOrChangeItsReturnTargetOnReplay() {
        service.checkout(checkout);
        clearInvocations(product);
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.create(command))
                        .getResultCode());
        var changed = new CheckoutCreateCommand(
                "merchant", "M001", "scope", 10000, "CNY", "test order", null, "different", null);
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.checkout(changed))
                        .getResultCode());
        verifyNoInteractions(product);
    }

    @Test
    void signingFailureBeforeOrderWritesKeepsTheStableInitialSessionIdForRetry() {
        doThrow(new CommonException(SESSION_UNAVAILABLE))
                .when(tokens)
                .issue(any(), anyString(), anyString(), anyString());
        assertSame(
                SESSION_UNAVAILABLE,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        var original = intent.get();
        assertEquals("INIT", original.state());
        assertNull(order.get());
        assertEquals(1, manager.rollbacks);
        verify(store, never()).insertOrder(any(), any(), anyString());
        verify(sessions, never()).insert(any());
        doAnswer(c -> ((CheckoutSession) c.getArgument(0)).id() + "." + "A".repeat(43))
                .when(tokens)
                .issue(any(), anyString(), anyString(), anyString());
        doAnswer(c -> admitted(c.getArgument(0))).when(product).authorize(any());
        assertEquals(original.initialSessionId(), service.checkout(checkout).sessionId());
        verify(store, times(1)).insertIntent(any());
    }

    @Test
    void rejectedReturnTargetIsCommittedAndReplayedWithoutCreatingAnOrder() {
        var bad = new CheckoutCreateCommand(
                "merchant", "M001", "scope", 10000, "CNY", "test order", null, "unapproved-target", null);
        when(codec.decodeCheckout(any())).thenReturn(bad);
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.checkout(bad)).getResultCode());
        assertEquals("REJECTED", intent.get().state());
        assertEquals(2, manager.commits);
        assertNull(order.get());
        clearInvocations(product);
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.checkout(bad)).getResultCode());
        verifyNoInteractions(product, sessions);
    }

    @Test
    void missingOriginalSessionOnCompletedReplayCannotMintAReplacement() {
        service.checkout(checkout);
        session.set(null);
        clearInvocations(sessions, product);
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        verify(sessions, never()).insert(any());
        verifyNoInteractions(product);
    }

    @Test
    void sessionInsertFailureRollsBackA1AndNeverMarksTheIntentCompleted() {
        doThrow(new CommonException(CONCURRENT_UPDATE)).when(sessions).insert(any());
        assertSame(
                CONCURRENT_UPDATE,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        assertEquals(1, manager.commits);
        assertEquals(1, manager.rollbacks);
        verify(store, never()).updateIntent(any(), anyLong());
        // Mock repositories cannot prove database row rollback; real PostgreSQL acceptance is separate.
    }

    @Test
    void checkoutDenialNeverPersistsAnOrderOrInitialSession() {
        doAnswer(call -> new OrderAdmissionDTO(
                        "admission",
                        intent.get().orderId(),
                        "merchant",
                        AdmissionDecision.DENIED,
                        "CONTRACT_NOT_ADMISSIBLE",
                        "a".repeat(64),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null))
                .when(product)
                .authorize(any());
        assertSame(
                CONTRACT_NOT_ADMITTING,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        assertEquals("REJECTED", intent.get().state());
        assertEquals(2, manager.commits);
        assertNull(order.get());
        clearInvocations(product);
        assertSame(
                CONTRACT_NOT_ADMITTING,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        verifyNoInteractions(product);
        verifyNoInteractions(sessions);
    }

    @Test
    void checkoutAtMaterializationCutoffNeverPersistsAnInitialSession() {
        doAnswer(call -> {
                    var original = admitted(call.getArgument(0));
                    return new OrderAdmissionDTO(
                            original.admissionId(),
                            original.orderId(),
                            original.payeeMerchantId(),
                            original.decision(),
                            original.reasonCode(),
                            original.requestDigest(),
                            original.contractId(),
                            1,
                            1L,
                            original.snapshotHash(),
                            original.compiledTermsHash(),
                            BusinessTime.external(now.minusMinutes(5)),
                            BusinessTime.external(now),
                            original.terms());
                })
                .when(product)
                .authorize(any());
        assertSame(
                ADMISSION_EXPIRED,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        assertEquals("EXPIRED", intent.get().state());
        assertEquals(2, manager.commits);
        assertNull(order.get());
        verify(store, never()).insertOrder(any(), any(), anyString());
        verifyNoInteractions(sessions);
    }

    @Test
    void checkoutRequiresItsOwnPermissionAndRejectsAnOuterTransactionBeforeA0() {
        actor.set(new AcquireActor("b".repeat(64), Set.of("pay:acquire:create")));
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        actor.set(new AcquireActor("b".repeat(64), Set.of("pay:acquire:checkout")));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> service.checkout(checkout))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(store, sessions, product);
    }

    @Test
    void admittedButAlreadyDueCheckoutCommitsAnUnpayableRejection() {
        doAnswer(c -> {
                    var original = admitted(c.getArgument(0));
                    return new OrderAdmissionDTO(
                            original.admissionId(),
                            original.orderId(),
                            original.payeeMerchantId(),
                            original.decision(),
                            original.reasonCode(),
                            original.requestDigest(),
                            original.contractId(),
                            original.revision(),
                            original.generation(),
                            original.snapshotHash(),
                            original.compiledTermsHash(),
                            BusinessTime.external(now.minusMinutes(15)),
                            BusinessTime.external(now.plusMinutes(5)),
                            original.terms());
                })
                .when(product)
                .authorize(any());
        assertSame(
                ORDER_NOT_PAYABLE,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        assertEquals("REJECTED", intent.get().state());
        assertNull(order.get());
        assertEquals(2, manager.commits);
        verifyNoInteractions(sessions);
        clearInvocations(product);
        assertSame(
                ORDER_NOT_PAYABLE,
                assertThrows(CommonException.class, () -> service.checkout(checkout))
                        .getResultCode());
        verifyNoInteractions(product);
    }

    static final class UnitTransactions extends AbstractPlatformTransactionManager {
        int commits;
        int rollbacks;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object value, TransactionDefinition definition) {
            assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED, definition.getIsolationLevel());
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commits++;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbacks++;
        }
    }
}
