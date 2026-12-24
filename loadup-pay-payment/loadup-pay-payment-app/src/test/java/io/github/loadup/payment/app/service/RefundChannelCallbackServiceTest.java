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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.payment.app.converter.RefundCallbackObservationConverter;
import io.github.loadup.payment.app.model.ChannelCallbackEndpoint;
import io.github.loadup.payment.app.model.RefundResultApplication;
import io.github.loadup.payment.app.port.ChannelCallbackEndpointResolver;
import io.github.loadup.payment.app.port.RefundResultCodec;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelNotificationGateway;
import io.github.loadup.payment.domain.gateway.RefundCallbackTargetGateway;
import io.github.loadup.payment.domain.model.RefundReceiptDisposition;
import io.github.loadup.payment.execution.model.ChannelNotificationAcknowledgement;
import io.github.loadup.payment.execution.model.ChannelNotificationInput;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.ChannelRefundNotificationHint;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import io.github.loadup.payment.execution.model.RefundObservation;
import io.github.loadup.payment.execution.model.VerifiedChannelRefundNotification;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class RefundChannelCallbackServiceTest {
    private static final String ENDPOINT_REF = "refund-endpoint";
    private static final String TENANT = "tenant";
    private static final String FACTS_DIGEST = "c".repeat(64);
    private final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(RefundCallbackObservationConverter.class.getPackageName());
    private final ChannelCallbackEndpointResolver endpoints = mock(ChannelCallbackEndpointResolver.class);
    private final RefundCallbackTargetGateway targets = mock(RefundCallbackTargetGateway.class);
    private final PaymentChannelNotificationGateway notifications = mock(PaymentChannelNotificationGateway.class);
    private final PaymentChannelGateway channels = mock(PaymentChannelGateway.class);
    private final RefundResultService results = mock(RefundResultService.class);
    private final RefundResultCodec facts = mock(RefundResultCodec.class);
    private final RefundCallbackObservationConverter converter =
            context.getBean(RefundCallbackObservationConverter.class);
    private final PaymentAcceptanceTransactions transactions =
            new PaymentAcceptanceTransactions(new PaymentAcceptanceServiceTest.UnitTransactions());
    private final RefundChannelCallbackService service = new RefundChannelCallbackService(
            endpoints, targets, notifications, channels, results, facts, converter, transactions);
    private final ChannelNotificationInput input = new ChannelNotificationInput(
            "application/json", Map.of("wechatpay-signature", List.of("sig")), "{\"refund\":true}".getBytes());

    private PreparedChannelRefund target() {
        return RefundResultFixtures.initial().prepared();
    }

    private RefundObservation query() {
        return new RefundObservation(
                target().refundId(),
                target().original(),
                target().channelRefundNo(),
                target().originalChannelTransactionNo(),
                ChannelRefundOutcome.Kind.SUCCEEDED,
                target().amount(),
                "vendor-refund-ref",
                RefundResultFixtures.NOW,
                RefundObservation.Source.QUERY_RESPONSE,
                "query-key",
                "a".repeat(64),
                null);
    }

    private VerifiedChannelRefundNotification verified(String notificationId, String sourceDigest, String vendorRef) {
        return new VerifiedChannelRefundNotification(target(), notificationId, vendorRef, "SUCCESS", sourceDigest);
    }

    private ChannelNotificationAcknowledgement acknowledgement(boolean success) {
        return new ChannelNotificationAcknowledgement(
                success ? 200 : 500, "text/plain", success ? "accepted" : "retry");
    }

    private void setup() {
        var endpoint = new ChannelCallbackEndpoint(
                target().original().channel(), target().original().bindingRevisionId());
        when(endpoints.resolve(ENDPOINT_REF)).thenReturn(Optional.of(endpoint));
        when(targets.find(
                        endpoint.bindingRevisionId(),
                        target().original().channelRequestNo(),
                        target().channelRefundNo()))
                .thenReturn(Optional.of(target()));
        when(notifications.identifyRefund(endpoint.channel(), endpoint.bindingRevisionId(), input))
                .thenAnswer(call -> {
                    assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                    return new ChannelRefundNotificationHint(
                            target().original().channelRequestNo(), target().channelRefundNo());
                });
        when(notifications.verifyRefund(target(), input)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return verified("notification-1", "b".repeat(64), "vendor-refund-ref");
        });
        when(results.rememberWechatNotice(any())).thenReturn(true);
        when(channels.queryRefund(target())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return query();
        });
        when(facts.factsDigest(any())).thenReturn(FACTS_DIGEST);
        when(results.record(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new RefundResultApplication(RefundReceiptDisposition.APPLIED, "receipt");
        });
        when(notifications.acknowledgement(any(), anyBoolean())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return acknowledgement(call.getArgument(1));
        });
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Test
    void verifiesPreparedRefundThenQueriesAndRecordsCallbackFactsBeforeAck() {
        setup();
        var prepared = target();
        var endpoint = new ChannelCallbackEndpoint(
                prepared.original().channel(), prepared.original().bindingRevisionId());

        var ack = service.receive(ENDPOINT_REF, input);

        assertEquals(acknowledgement(true), ack);
        var captured = ArgumentCaptor.forClass(RefundObservation.class);
        verify(results).record(captured.capture());
        assertEquals(RefundObservation.Source.CALLBACK, captured.getValue().source());
        assertEquals(
                "refund-notification:" + DigestUtils.sha256("14:notification-1" + FACTS_DIGEST),
                captured.getValue().receiptKey());
        var calls = inOrder(notifications, channels, results);
        verify(endpoints).resolve(ENDPOINT_REF);
        verify(targets)
                .find(endpoint.bindingRevisionId(), prepared.original().channelRequestNo(), prepared.channelRefundNo());
        calls.verify(notifications).identifyRefund(endpoint.channel(), endpoint.bindingRevisionId(), input);
        calls.verify(notifications).verifyRefund(prepared, input);
        calls.verify(results).rememberWechatNotice(any());
        calls.verify(channels).queryRefund(prepared);
        calls.verify(results).record(any(RefundObservation.class));
        calls.verify(notifications).acknowledgement(endpoint.channel(), true);
    }

    @Test
    void conflictBeforeQueryOrFailureToCommitNoticeCannotBeAcknowledged() {
        setup();
        when(results.rememberWechatNotice(any())).thenReturn(false).thenThrow(new IllegalStateException("rollback"));
        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));
        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));
        verify(channels, never()).queryRefund(any());
        verify(results, never()).record(any());
    }

    @Test
    void verificationFailureDoesNotQueryOrRecord() {
        setup();
        doThrow(new CommonException(PaymentResultCodeEnum.SNAPSHOT_INVALID))
                .when(notifications)
                .verifyRefund(target(), input);

        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));

        verify(channels, never()).queryRefund(any());
        verify(results, never()).record(any());
        verify(notifications).acknowledgement(target().original().channel(), false);
    }

    @Test
    void mismatchedQueryAmountReturnsNegativeAck() {
        setup();
        var q = query();
        when(channels.queryRefund(target()))
                .thenReturn(new RefundObservation(
                        q.refundId(),
                        q.original(),
                        q.channelRefundNo(),
                        q.originalChannelTransactionNo(),
                        q.kind(),
                        Money.ofMinor(1, "CNY"),
                        q.channelRefundTransactionNo(),
                        q.succeededAt(),
                        q.source(),
                        q.receiptKey(),
                        q.sourceDigest(),
                        null));

        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));
        verify(results, never()).record(any());
        verify(notifications).acknowledgement(target().original().channel(), false);
    }

    @Test
    void mismatchedQueryRefundIdAndOriginalTransactionReturnNegativeAck() {
        setup();
        var q = query();
        when(channels.queryRefund(target()))
                .thenReturn(
                        new RefundObservation(
                                "other-refund",
                                q.original(),
                                q.channelRefundNo(),
                                q.originalChannelTransactionNo(),
                                q.kind(),
                                q.amount(),
                                q.channelRefundTransactionNo(),
                                q.succeededAt(),
                                q.source(),
                                q.receiptKey(),
                                q.sourceDigest(),
                                null),
                        new RefundObservation(
                                q.refundId(),
                                q.original(),
                                q.channelRefundNo(),
                                "other-original-transaction",
                                q.kind(),
                                q.amount(),
                                q.channelRefundTransactionNo(),
                                q.succeededAt(),
                                q.source(),
                                q.receiptKey(),
                                q.sourceDigest(),
                                null));

        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));
        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));

        verify(results, never()).record(any());
        verify(notifications, times(2)).acknowledgement(target().original().channel(), false);
    }

    @Test
    void lookupOriginalBindingMismatchStopsBeforeVerificationOrQuery() {
        setup();
        var original = target().original();
        var otherOriginal = new ChannelPaymentIdentity(
                original.paymentId(),
                original.attemptId(),
                original.channel(),
                "other-binding",
                original.accountScopeHash(),
                original.channelRequestNo());
        var wrongTarget = new PreparedChannelRefund(
                otherOriginal,
                target().refundId(),
                target().channelRefundNo(),
                target().amount(),
                target().originalAmount(),
                target().originalChannelTransactionNo());
        when(targets.find(anyString(), anyString(), anyString())).thenReturn(Optional.of(wrongTarget));

        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));
        verify(notifications, never()).verifyRefund(any(), any());
        verify(channels, never()).queryRefund(any());
        verify(results, never()).record(any());
    }

    @Test
    void verifiedTargetMismatchStopsBeforeChannelQuery() {
        setup();
        var original = target().original();
        var otherOriginal = new ChannelPaymentIdentity(
                original.paymentId(),
                "other-attempt",
                original.channel(),
                original.bindingRevisionId(),
                original.accountScopeHash(),
                original.channelRequestNo());
        var wrongTarget = new PreparedChannelRefund(
                otherOriginal,
                target().refundId(),
                target().channelRefundNo(),
                target().amount(),
                target().originalAmount(),
                target().originalChannelTransactionNo());
        when(notifications.verifyRefund(target(), input))
                .thenReturn(new VerifiedChannelRefundNotification(
                        wrongTarget, "notification-1", "vendor-refund-ref", "SUCCESS", "b".repeat(64)));

        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));
        verify(channels, never()).queryRefund(any());
        verify(results, never()).record(any());
    }

    @Test
    void verifiedVendorRefundReferenceMismatchIsRecordedUnderTheRefundLock() {
        setup();
        when(notifications.verifyRefund(target(), input))
                .thenReturn(verified("notification-1", "b".repeat(64), "another-vendor-ref"));
        when(results.record(any()))
                .thenReturn(new RefundResultApplication(RefundReceiptDisposition.CONFLICT, "conflict"));

        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));

        verify(channels).queryRefund(target());
        verify(results).record(any());
        verify(notifications).acknowledgement(target().original().channel(), false);
    }

    @Test
    void resultConflictOrFailureReturnsNegativeAck() {
        setup();
        when(results.record(any()))
                .thenReturn(new RefundResultApplication(RefundReceiptDisposition.CONFLICT, "conflict"));
        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));
        when(results.record(any())).thenThrow(new IllegalStateException("unavailable"));
        assertEquals(acknowledgement(false), service.receive(ENDPOINT_REF, input));
        verify(notifications, times(2)).acknowledgement(target().original().channel(), false);
    }

    @Test
    void unknownQueryCanBeRecordedAndAcknowledged() {
        setup();
        var q = new RefundObservation(
                target().refundId(),
                target().original(),
                target().channelRefundNo(),
                target().originalChannelTransactionNo(),
                ChannelRefundOutcome.Kind.UNKNOWN,
                target().amount(),
                null,
                null,
                RefundObservation.Source.QUERY_RESPONSE,
                "unknown-key",
                "a".repeat(64),
                null);
        when(channels.queryRefund(target())).thenReturn(q);

        assertEquals(acknowledgement(true), service.receive(ENDPOINT_REF, input));
        verify(results).record(any(RefundObservation.class));
        verify(notifications).acknowledgement(target().original().channel(), true);
    }

    @Test
    void sameEventWithChangedFactsGetsDifferentReceiptKeyAndCanProgress() {
        setup();
        when(notifications.verifyRefund(target(), input))
                .thenReturn(
                        verified("notification-1", "b".repeat(64), "vendor-refund-ref"),
                        verified("notification-1", "d".repeat(64), "vendor-refund-ref"));
        var unknown = new RefundObservation(
                target().refundId(),
                target().original(),
                target().channelRefundNo(),
                target().originalChannelTransactionNo(),
                ChannelRefundOutcome.Kind.UNKNOWN,
                target().amount(),
                null,
                null,
                RefundObservation.Source.QUERY_RESPONSE,
                "unknown-key",
                "a".repeat(64),
                null);
        when(channels.queryRefund(target())).thenReturn(unknown, query());
        when(facts.factsDigest(any())).thenReturn("c".repeat(64), "f".repeat(64));

        service.receive(ENDPOINT_REF, input);
        service.receive(ENDPOINT_REF, input);
        var captured = ArgumentCaptor.forClass(RefundObservation.class);
        verify(results, times(2)).record(captured.capture());
        assertNotEquals(
                captured.getAllValues().get(0).receiptKey(),
                captured.getAllValues().get(1).receiptKey());
        verify(notifications, times(2)).acknowledgement(target().original().channel(), true);
    }

    @Test
    void unknownEndpointThrowsWithoutProducingAcknowledgement() {
        when(endpoints.resolve(ENDPOINT_REF)).thenReturn(Optional.empty());

        assertThrows(CommonException.class, () -> service.receive(ENDPOINT_REF, input));
        verify(notifications, never()).acknowledgement(any(), anyBoolean());
    }
}
