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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.contracts.payment.PaymentOutcomeAckDTO;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.app.port.PaymentAcquireClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentAcquireOutcomeDeliveryTest {
    final PaymentOutcomeDeliverySupport support = mock(PaymentOutcomeDeliverySupport.class);
    final PaymentAcquireClient acquire = mock(PaymentAcquireClient.class);
    final Clock clock = Clock.fixed(Instant.parse("2026-10-23T04:00:00Z"), BusinessTime.zone());
    final LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), clock.getZone());
    final PaymentAcquireOutcomeDelivery delivery = new PaymentAcquireOutcomeDelivery(support, acquire, clock);
    final TaskExecution event = eventWithLease(now.plusSeconds(10));

    TaskExecution eventWithLease(LocalDateTime leaseUntil) {
        return new TaskExecution(
                "queue-event",
                PaymentDeliveryRoutes.ACQUIRE,
                "payment",
                now,
                TaskStatus.RUNNING,
                1,
                1,
                leaseUntil,
                null,
                "{}",
                OutcomeDeliveryFixtures.snapshot(true, true, PaymentDeliveryRoutes.ACQUIRE)
                        .envelope()
                        .occurredAt()
                        .toInstant(),
                null);
    }

    @BeforeEach
    void setup() {
        when(support.load(any(TaskExecution.class), any()))
                .thenReturn(OutcomeDeliveryFixtures.snapshot(true, true, PaymentDeliveryRoutes.ACQUIRE));
        when(acquire.accept(any(), any())).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new PaymentOutcomeAckDTO("delivery", "evidence", "payment", 2, "evidence", 2, true);
        });
    }

    @Test
    void originalEnvelopeAndIdempotencyIdentityAreRetainedAcrossRetry() {
        delivery.deliver(event);
        delivery.deliver(event);
        verify(acquire, times(2))
                .accept(
                        eq(OutcomeDeliveryFixtures.snapshot(true, true, PaymentDeliveryRoutes.ACQUIRE)
                                .envelope()),
                        any());
    }

    @Test
    void capsBudgetToRemainingLeaseMinusCommitReserve() {
        delivery.deliver(eventWithLease(now.plus(Duration.ofMillis(600))));
        verify(acquire)
                .accept(
                        OutcomeDeliveryFixtures.snapshot(true, true, PaymentDeliveryRoutes.ACQUIRE)
                                .envelope(),
                        Duration.ofMillis(350));
    }

    @Test
    void doesNotSendWhenLeaseCannotCoverCommitReserve() {
        var failed = assertThrows(
                CommonException.class, () -> delivery.deliver(eventWithLease(now.plus(Duration.ofMillis(250)))));
        assertSame(DEPENDENCY_UNAVAILABLE, failed.getResultCode());
        verifyNoInteractions(acquire);
    }

    @Test
    void lostAckRetriesOnlyOnNextDeliveryWithUnchangedIdentity() {
        when(acquire.accept(any(), any()))
                .thenThrow(new CommonException(DEPENDENCY_UNAVAILABLE))
                .thenReturn(new PaymentOutcomeAckDTO("delivery", "evidence", "payment", 2, "evidence", 2, true));
        assertThrows(CommonException.class, () -> delivery.deliver(event));
        verify(acquire, times(1)).accept(any(), any());
        delivery.deliver(event);
        verify(acquire, times(2))
                .accept(
                        eq(OutcomeDeliveryFixtures.snapshot(true, true, PaymentDeliveryRoutes.ACQUIRE)
                                .envelope()),
                        any());
    }

    @Test
    void wrongPaymentVersionOrDeliveryCannotCompleteTheQueue() {
        when(acquire.accept(any(), any()))
                .thenReturn(new PaymentOutcomeAckDTO("delivery", "evidence", "payment", 3, "evidence", 2, true));
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> delivery.deliver(event))
                        .getResultCode());
        when(acquire.accept(any(), any()))
                .thenReturn(new PaymentOutcomeAckDTO("other-delivery", "evidence", "payment", 2, "evidence", 2, true));
        assertThrows(CommonException.class, () -> delivery.deliver(event));
    }

    @Test
    void rejectedOrMismatchedEvidenceAckIsNotASuccessfulDelivery() {
        when(acquire.accept(any(), any()))
                .thenReturn(new PaymentOutcomeAckDTO("delivery", "evidence", "payment", 2, "other-proof", 2, true));
        assertThrows(CommonException.class, () -> delivery.deliver(event));
        when(acquire.accept(any(), any()))
                .thenReturn(new PaymentOutcomeAckDTO("delivery", "evidence", "payment", 2, "evidence", 2, false));
        assertThrows(CommonException.class, () -> delivery.deliver(event));
    }

    @Test
    void downstreamFailurePropagatesForIndependentOutboxRetry() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(acquire).accept(any(), any());
        assertThrows(CommonException.class, () -> delivery.deliver(event));
    }
}
