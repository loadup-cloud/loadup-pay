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
package io.github.loadup.payment.app.service;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INPUT_ALREADY_BOUND;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INPUT_EXPIRED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.payment.H5SceneInteractionDTO;
import io.github.loadup.contracts.payment.H5SceneType;
import io.github.loadup.contracts.payment.NoInteractionDTO;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.app.port.PaymentInputCipher;
import io.github.loadup.payment.client.command.PaymentExecuteCommand;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentInputGateway;
import io.github.loadup.payment.domain.model.PaymentInput;
import io.github.loadup.payment.domain.model.PaymentInputState;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentInputAccessTest {
    private static final String TENANT = "tenant";
    private static final String ATTEMPT = "attempt";
    private static final String INPUT_REF = "prepared-input";
    private static final LocalDateTime NOW = AttemptFixtures.NOW;

    private final PaymentInputGateway inputs = mock(PaymentInputGateway.class);
    private final PaymentAcceptanceGateway payments = mock(PaymentAcceptanceGateway.class);
    private final PaymentAcceptanceCodec codec = mock(PaymentAcceptanceCodec.class);
    private final PaymentInputCipher cipher = mock(PaymentInputCipher.class);
    private final PaymentAcceptanceServiceTest.UnitTransactions manager =
            new PaymentAcceptanceServiceTest.UnitTransactions();
    private final PaymentAcceptanceTransactions transactions = new PaymentAcceptanceTransactions(manager);
    private final Clock clock = Clock.fixed(NOW.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone());
    private final PaymentInputAccess access =
            new PaymentInputAccess(inputs, payments, codec, cipher, transactions, clock);
    private final PaymentExecuteCommand command = command(INPUT_REF);
    private final StoredPaymentAcceptance accepted = AttemptFixtures.accepted(true);

    private static PaymentExecuteCommand command(String inputRef) {
        var base = PaymentFixtures.command();
        return new PaymentExecuteCommand(
                base.paymentId(),
                base.orderId(),
                base.allocationId(),
                base.admissionId(),
                base.payeeMerchantId(),
                base.amountMinor(),
                base.currency(),
                base.requestDigest(),
                base.choice(),
                inputRef,
                base.admittedTerms(),
                base.subject(),
                base.payableUntil());
    }

    private PaymentInput input(PaymentInputState state, String boundAttemptId, LocalDateTime expiresAt) {
        return input(state, boundAttemptId, expiresAt, null);
    }

    private PaymentInput input(
            PaymentInputState state, String boundAttemptId, LocalDateTime expiresAt, LocalDateTime redactedAt) {
        return new PaymentInput(
                INPUT_REF,
                command.paymentId(),
                command.orderId(),
                command.allocationId(),
                command.payeeMerchantId(),
                PaymentAmounts.cnyAmount(command.amountMinor(), command.currency()),
                "action",
                PaymentBrand.WECHAT,
                PaymentMethod.H5,
                accepted.callerServiceId(),
                "v1",
                "a".repeat(64),
                "vault-key",
                2,
                redactedAt == null ? "vault:v2:ciphertext" : null,
                NOW.minusMinutes(2),
                expiresAt,
                redactedAt,
                state,
                boundAttemptId,
                state == PaymentInputState.BOUND ? 1 : 0);
    }

    @Test
    void bindsTheOriginalH5InputInTheAcceptanceTransactionThenOpensOnlyThatAttemptInput() {
        var initInput = input(PaymentInputState.INIT, null, NOW.plusMinutes(2));
        var boundInput = new AtomicReference<PaymentInput>();
        when(codec.decode(accepted)).thenReturn(command);
        when(inputs.lock(INPUT_REF)).thenAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return Optional.of(boundInput.get() == null ? initInput : boundInput.get());
        });
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    boundInput.set(call.getArgument(0));
                    return null;
                })
                .when(inputs)
                .bind(any(PaymentInput.class), eq(0L));
        when(payments.find(command.paymentId())).thenReturn(Optional.of(accepted));
        when(inputs.find(INPUT_REF)).thenAnswer(call -> Optional.ofNullable(boundInput.get()));
        var interaction = new H5SceneInteractionDTO("203.0.113.10", H5SceneType.WAP);
        when(cipher.decrypt(initInput.bind(ATTEMPT, NOW))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return interaction;
        });

        transactions.writeLocal(() -> {
            access.bindToAttempt(accepted, ATTEMPT, NOW);
            return Boolean.TRUE;
        });
        assertEquals(ATTEMPT, boundInput.get().boundAttemptId());
        assertEquals(PaymentInputState.BOUND, boundInput.get().state());
        assertEquals(1, boundInput.get().rowVersion());

        assertSame(interaction, access.openForAttempt(command.paymentId(), ATTEMPT));
        verify(inputs).lock(INPUT_REF);
        verify(inputs).bind(boundInput.get(), 0L);
        verify(cipher).decrypt(boundInput.get());
    }

    @Test
    void rejectsExpiredOrAnotherAttemptsBoundInputWithoutDecrypting() {
        when(codec.decode(accepted)).thenReturn(command);
        when(payments.find(command.paymentId())).thenReturn(Optional.of(accepted));

        var expired = input(PaymentInputState.BOUND, ATTEMPT, NOW.minusNanos(1));
        when(inputs.find(INPUT_REF)).thenReturn(Optional.of(expired));
        assertSame(
                INPUT_EXPIRED,
                assertThrows(CommonException.class, () -> access.openForAttempt(command.paymentId(), ATTEMPT))
                        .getResultCode());

        var redacted = input(PaymentInputState.BOUND, ATTEMPT, NOW.minusSeconds(1), NOW);
        assertTrue(redacted.expired(NOW.minusMinutes(1)));
        when(inputs.find(INPUT_REF)).thenReturn(Optional.of(redacted));
        assertSame(
                INPUT_EXPIRED,
                assertThrows(CommonException.class, () -> access.openForAttempt(command.paymentId(), ATTEMPT))
                        .getResultCode());

        var foreign = input(PaymentInputState.BOUND, "other-attempt", NOW.plusMinutes(2));
        when(inputs.find(INPUT_REF)).thenReturn(Optional.of(foreign));
        assertSame(
                INPUT_ALREADY_BOUND,
                assertThrows(CommonException.class, () -> access.openForAttempt(command.paymentId(), ATTEMPT))
                        .getResultCode());
        verifyNoInteractions(cipher);
    }

    @Test
    void newWechatH5AcceptanceRejectsMissingSceneReference() {
        var failure = assertThrows(
                CommonException.class,
                () -> transactions.writeLocal(() -> {
                    access.requireNewAcceptance("acquire", command(null), NOW);
                    return Boolean.TRUE;
                }));
        assertEquals(PaymentResultCodeEnum.INVALID_ARGUMENT, failure.getResultCode());
        verifyNoInteractions(inputs, cipher);
    }

    @Test
    void h5WithoutPreparedReferenceReturnsNoInteractionWithoutLookingUpOrDecryptingInput() {
        var noInputCommand = command(null);
        when(codec.decode(accepted)).thenReturn(noInputCommand);
        when(payments.find(noInputCommand.paymentId())).thenReturn(Optional.of(accepted));

        assertInstanceOf(NoInteractionDTO.class, access.openForAttempt(noInputCommand.paymentId(), ATTEMPT));

        verifyNoInteractions(inputs, cipher);
    }

    @Test
    void newAcceptanceLocksTheMatchingInitInputAndRejectsAnExpiredReference() {
        when(inputs.lock(INPUT_REF)).thenAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return Optional.of(input(PaymentInputState.INIT, null, NOW.plusMinutes(2)));
        });
        transactions.writeLocal(() -> {
            access.requireNewAcceptance("acquire", command, NOW);
            return Boolean.TRUE;
        });
        verify(inputs).lock(INPUT_REF);

        doReturn(Optional.of(input(PaymentInputState.INIT, null, NOW)))
                .when(inputs)
                .lock(INPUT_REF);
        var failure = assertThrows(
                CommonException.class,
                () -> transactions.writeLocal(() -> {
                    access.requireNewAcceptance("acquire", command, NOW);
                    return Boolean.TRUE;
                }));
        assertEquals(INPUT_EXPIRED, failure.getResultCode());
        verify(inputs, never()).bind(any(PaymentInput.class), anyLong());
    }
}
