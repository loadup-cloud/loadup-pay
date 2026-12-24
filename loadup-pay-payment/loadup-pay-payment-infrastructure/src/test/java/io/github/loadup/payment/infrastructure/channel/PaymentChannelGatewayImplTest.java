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
package io.github.loadup.payment.infrastructure.channel;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.money.Money;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.app.service.PaymentChannelRequestFactory;
import io.github.loadup.payment.channel.api.facade.ChannelPaymentFacade;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.payment.domain.gateway.ChannelBindingGateway;
import io.github.loadup.payment.execution.error.ChannelSubmissionRejected;
import io.github.loadup.payment.execution.model.AlipayAccountIdentity;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelPaymentCodeInput;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentRequest;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.PreparedChannelPayment;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import io.github.loadup.payment.execution.model.RefundObservation;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentChannelGatewayImplTest {
    private static final Consumer<PaymentObservation> BEFORE_CLOSE = ignored -> {};
    private static final Money AMOUNT = Money.ofMinor(2500, "CNY");
    private static final String HASH = "a".repeat(64);

    private final ChannelPaymentFacade channels = mock(ChannelPaymentFacade.class);
    private final ChannelBindingGateway bindings = mock(ChannelBindingGateway.class);
    private final PaymentChannelRequestFactory requests = mock(PaymentChannelRequestFactory.class);
    private final PaymentChannelGatewayImpl gateway = new PaymentChannelGatewayImpl(channels, bindings, requests);
    private final ChannelPaymentIdentity identity = new ChannelPaymentIdentity(
            "payment-1", "attempt-1", PaymentBrand.ALIPAY, "frozen-revision", HASH, "request-1");
    private final ChannelPaymentTarget target = new ChannelPaymentTarget(identity, AMOUNT);
    private final ChannelBindingRevision frozenRevision = new ChannelBindingRevision(
            "frozen-revision",
            "merchant-1",
            PaymentBrand.ALIPAY,
            AccessMode.DIRECT,
            HASH,
            "credential-ref",
            "7",
            new AlipayAccountIdentity("app", "seller", null, null, null),
            Set.of(PaymentMethod.PAYMENT_CODE));
    private final ChannelExecutionContext expectedContext = new ChannelExecutionContext(frozenRevision);

    private static ChannelPaymentSubmission paymentSubmission(ChannelPaymentIdentity identity) {
        return new ChannelPaymentSubmission(identity, AMOUNT, paymentObservation(identity), null);
    }

    private static PaymentObservation paymentObservation(ChannelPaymentIdentity identity) {
        return new PaymentObservation(
                identity,
                ChannelPaymentOutcome.Kind.ACCEPTED,
                AMOUNT,
                null,
                null,
                PaymentObservation.Source.QUERY_RESPONSE,
                "receipt-1",
                "b".repeat(64));
    }

    private static RefundObservation refundObservation(PreparedChannelRefund refund) {
        return new RefundObservation(
                refund.refundId(),
                refund.original(),
                refund.channelRefundNo(),
                refund.originalChannelTransactionNo(),
                ChannelRefundOutcome.Kind.ACCEPTED,
                refund.amount(),
                null,
                null,
                RefundObservation.Source.QUERY_RESPONSE,
                "receipt-2",
                "c".repeat(64),
                null);
    }

    @Test
    void resolvesFrozenRevisionAndForwardsContextForPaymentRecoveryAndRefundQueries() {
        var payment = new PreparedChannelPayment(identity, AMOUNT, PaymentMethod.PAYMENT_CODE, 1, "input-ref");
        var paymentRequest = new ChannelPaymentRequest(
                payment,
                "subject",
                OffsetDateTime.parse("2026-10-23T12:00:00Z"),
                new ChannelPaymentCodeInput("123456"));
        var refund = new PreparedChannelRefund(
                identity, "refund-1", "channel-refund-1", Money.ofMinor(500, "CNY"), AMOUNT, "channel-payment-1");
        var paymentResult = paymentSubmission(identity);
        var queryResult = paymentObservation(identity);
        var recovery = new ChannelPaymentRecovery(
                identity, AMOUNT, PaymentMethod.PAYMENT_CODE, 1, OffsetDateTime.parse("2026-10-24T12:00:00Z"));
        var recoveryResult = paymentSubmission(identity);
        var refundResult = refundObservation(refund);
        when(bindings.findRevision("frozen-revision")).thenReturn(Optional.of(frozenRevision));
        when(requests.create(payment)).thenReturn(paymentRequest);
        when(channels.submit(expectedContext, paymentRequest)).thenReturn(paymentResult);
        when(channels.query(expectedContext, target)).thenReturn(queryResult);
        when(channels.recover(expectedContext, recovery)).thenReturn(recoveryResult);
        when(channels.close(expectedContext, target, BEFORE_CLOSE)).thenReturn(queryResult);
        when(channels.submitRefund(expectedContext, refund)).thenReturn(refundResult);
        when(channels.queryRefund(expectedContext, refund)).thenReturn(refundResult);
        when(channels.recoverRefund(expectedContext, refund)).thenReturn(refundResult);

        assertSame(paymentResult, gateway.submit(payment));
        assertSame(queryResult, gateway.query(target));
        assertSame(recoveryResult, gateway.recover(recovery));
        assertSame(queryResult, gateway.close(target, BEFORE_CLOSE));
        assertSame(refundResult, gateway.submitRefund(refund));
        assertSame(refundResult, gateway.queryRefund(refund));
        assertSame(refundResult, gateway.recoverRefund(refund));
        verify(bindings, times(7)).findRevision("frozen-revision");
        verify(bindings, never()).lockActive(anyString(), any(), anySet(), any());
        verify(requests).create(payment);
        verify(channels).submit(expectedContext, paymentRequest);
        verify(channels).query(expectedContext, target);
        verify(channels).recover(expectedContext, recovery);
        verify(channels).close(expectedContext, target, BEFORE_CLOSE);
        verify(channels).submitRefund(expectedContext, refund);
        verify(channels).queryRefund(expectedContext, refund);
        verify(channels).recoverRefund(expectedContext, refund);
        verifyNoMoreInteractions(requests);
    }

    @Test
    void recoveryUsesFrozenContextWithoutCreatingARequestOrConsultingActiveBinding() {
        var recovery = new ChannelPaymentRecovery(
                identity, AMOUNT, PaymentMethod.PAYMENT_CODE, 1, OffsetDateTime.parse("2026-10-24T12:00:00Z"));
        var result = paymentSubmission(identity);
        when(bindings.findRevision("frozen-revision")).thenReturn(Optional.of(frozenRevision));
        when(channels.recover(expectedContext, recovery)).thenReturn(result);

        assertSame(result, gateway.recover(recovery));

        verify(bindings).findRevision("frozen-revision");
        verify(bindings, never()).lockActive(anyString(), any(), anySet(), any());
        verify(channels).recover(expectedContext, recovery);
        verifyNoInteractions(requests);
        verifyNoMoreInteractions(channels);
    }

    @Test
    void capabilityLookupNeverResolvesBindingsAndRemainsLocalInsideTransaction() {
        var refund = new PreparedChannelRefund(
                identity, "refund-1", "channel-refund-1", Money.ofMinor(500, "CNY"), AMOUNT, "channel-payment-1");
        when(channels.canRefund(refund)).thenReturn(true);

        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertTrue(gateway.canRefund(refund));
        } finally {
            TransactionSynchronizationManager.clear();
        }

        verify(channels).canRefund(refund);
        verifyNoInteractions(bindings);
        verifyNoInteractions(requests);
        verifyNoMoreInteractions(channels);
    }

    @Test
    void activeTransactionStopsBeforeBindingOrFacadeIo() {
        var recovery = new ChannelPaymentRecovery(
                identity, AMOUNT, PaymentMethod.PAYMENT_CODE, 1, OffsetDateTime.parse("2026-10-24T12:00:00Z"));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(CommonException.class, () -> gateway.query(target));
            assertThrows(CommonException.class, () -> gateway.recover(recovery));
            assertThrows(CommonException.class, () -> gateway.close(target, BEFORE_CLOSE));
        } finally {
            TransactionSynchronizationManager.clear();
        }
        verifyNoInteractions(bindings, channels);
    }

    @Test
    void onlyRequestConstructionCanTurnExpiryIntoLocalRejection() {
        var payment = new PreparedChannelPayment(identity, AMOUNT, PaymentMethod.PAYMENT_CODE, 1, "input-ref");
        var request = new ChannelPaymentRequest(
                payment,
                "subject",
                OffsetDateTime.parse("2026-10-23T12:00:00Z"),
                new ChannelPaymentCodeInput("123456"));
        var failure = new CommonException(PaymentResultCodeEnum.PAYMENT_EXPIRED);
        when(bindings.findRevision("frozen-revision")).thenReturn(Optional.of(frozenRevision));
        when(requests.create(payment)).thenThrow(failure).thenReturn(request);
        assertSame(
                failure,
                assertThrows(ChannelSubmissionRejected.class, () -> gateway.submit(payment))
                        .getCause());
        verifyNoInteractions(channels);
        when(channels.submit(expectedContext, request)).thenThrow(failure);
        assertSame(failure, assertThrows(CommonException.class, () -> gateway.submit(payment)));
    }

    @Test
    void missingFrozenRevisionPreventsProviderInvocation() {
        when(bindings.findRevision("frozen-revision")).thenReturn(Optional.empty());
        assertThrows(CommonException.class, () -> gateway.query(target));
        verify(bindings).findRevision("frozen-revision");
        verifyNoInteractions(channels, requests);
    }
}
