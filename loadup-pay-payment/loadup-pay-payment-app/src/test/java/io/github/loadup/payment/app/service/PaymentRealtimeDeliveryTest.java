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
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.event.payment.PaymentSnapshotEventDTO;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.app.port.PaymentRealtimeClient;
import io.github.loadup.payment.app.port.PaymentSnapshotEnvelopeCodec;
import io.github.loadup.realtime.client.dto.ProjectionAckDTO;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentRealtimeDeliveryTest {
    final TaskTemplate outbox = mock(TaskTemplate.class);
    final PaymentSnapshotEnvelopeCodec codec = mock(PaymentSnapshotEnvelopeCodec.class);
    final PaymentRealtimeClient client = mock(PaymentRealtimeClient.class);
    final Clock clock = Clock.fixed(Instant.parse("2026-10-23T04:00:00Z"), BusinessTime.zone());
    final LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), clock.getZone());
    final PaymentRealtimeDelivery delivery = new PaymentRealtimeDelivery(outbox, codec, client, clock);
    final EventEnvelope<PaymentSnapshotEventDTO> snapshot = new EventEnvelope<>(
            "delivery",
            "proof",
            "payment",
            PaymentDeliveryRoutes.REALTIME,
            1,
            "payment",
            2,
            BusinessTime.external(AttemptFixtures.NOW),
            new PaymentSnapshotEventDTO(
                    "payment",
                    "order",
                    "merchant",
                    4000,
                    "CNY",
                    PaymentState.SUCCEEDED,
                    PaymentBrand.WECHAT,
                    AccessMode.DIRECT,
                    BusinessTime.external(AttemptFixtures.NOW),
                    BusinessTime.external(AttemptFixtures.NOW),
                    2,
                    null));
    final TaskExecution event = eventWithLease(now.plusSeconds(10));

    private TaskExecution eventWithLease(LocalDateTime leaseUntil) {
        return new TaskExecution(
                "queue",
                PaymentDeliveryRoutes.REALTIME,
                "delivery",
                now,
                TaskStatus.RUNNING,
                1,
                1,
                leaseUntil,
                null,
                "payload",
                snapshot.occurredAt().toInstant(),
                null);
    }

    @BeforeEach
    void setup() {
        when(outbox.find("queue"))
                .thenReturn(Optional.of(
                        new TaskExecution("queue", PaymentDeliveryRoutes.REALTIME, "delivery", "RUNNING", 1, null)));
        when(codec.decode("payload")).thenReturn(snapshot);
        when(client.apply(eq(snapshot), any(Duration.class))).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new ProjectionAckDTO("delivery", "proof", "payment", "payment", 2, 2, "APPLIED", true);
        });
    }

    void send() {
        delivery.deliver(event);
    }

    @Test
    void sendsTheCompleteOriginalSnapshotWithoutAnyLiveTradingDatabaseLookup() {
        send();
        verify(client).apply(snapshot, Duration.ofMillis(9_750));
    }

    @Test
    void aStaleSnapshotAckCanCompleteItsIndependentTarget() {
        when(client.apply(eq(snapshot), any(Duration.class)))
                .thenReturn(new ProjectionAckDTO("delivery", "proof", "payment", "payment", 2, 5, "STALE", true));
        assertDoesNotThrow(this::send);
    }

    @Test
    void wrongSourceVersionOrOlderProjectedVersionCannotBeAValidAck() {
        when(client.apply(eq(snapshot), any(Duration.class)))
                .thenReturn(new ProjectionAckDTO("delivery", "proof", "payment", "payment", 3, 3, "APPLIED", true));
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, this::send).getResultCode());
        when(client.apply(eq(snapshot), any(Duration.class)))
                .thenReturn(new ProjectionAckDTO("delivery", "proof", "payment", "payment", 2, 1, "APPLIED", true));
        assertThrows(CommonException.class, this::send);
    }

    @Test
    void downstreamFailureRemainsAnIndependentRetry() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(client).apply(eq(snapshot), any(Duration.class));
        assertThrows(CommonException.class, this::send);
    }

    @Test
    void queueRegistrationCannotBeBypassed() {
        when(outbox.find("queue")).thenReturn(Optional.empty());
        assertThrows(CommonException.class, this::send);
        verify(client, never()).apply(any(), any());
    }

    @Test
    void capsBudgetToRemainingLeaseMinusCommitReserve() {
        delivery.deliver(eventWithLease(now.plus(Duration.ofMillis(600))));
        verify(client).apply(snapshot, Duration.ofMillis(350));
    }

    @Test
    void doesNotSendWhenLeaseCannotCoverCommitReserve() {
        var failed = assertThrows(
                CommonException.class, () -> delivery.deliver(eventWithLease(now.plus(Duration.ofMillis(250)))));
        assertSame(DEPENDENCY_UNAVAILABLE, failed.getResultCode());
        verifyNoInteractions(client);
    }
}
