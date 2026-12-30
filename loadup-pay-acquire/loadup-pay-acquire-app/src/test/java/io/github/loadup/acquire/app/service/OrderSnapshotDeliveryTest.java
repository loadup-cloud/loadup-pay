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

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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

import io.github.loadup.acquire.app.port.AcquireRealtimeClient;
import io.github.loadup.acquire.app.port.OrderSnapshotEnvelopeCodec;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.event.acquire.OrderSnapshotEventDTO;
import io.github.loadup.realtime.client.dto.ProjectionAckDTO;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class OrderSnapshotDeliveryTest {
    final TaskTemplate outbox = mock(TaskTemplate.class);
    final OrderSnapshotEnvelopeCodec codec = mock(OrderSnapshotEnvelopeCodec.class);
    final AcquireRealtimeClient client = mock(AcquireRealtimeClient.class);
    final Clock clock = Clock.fixed(Instant.parse("2026-10-23T04:00:00Z"), BusinessTime.zone());
    final LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), clock.getZone());
    final OrderSnapshotDelivery delivery = new OrderSnapshotDelivery(outbox, codec, client, clock);
    final EventEnvelope<OrderSnapshotEventDTO> snapshot = new EventEnvelope<>(
            "delivery",
            "change",
            "acquire",
            OrderSnapshotEvents.DELIVERY_TYPE,
            1,
            "order",
            2,
            BusinessTime.external(CheckoutFixtures.NOW),
            new OrderSnapshotEventDTO(
                    "order",
                    "merchant",
                    "M001",
                    10000,
                    "CNY",
                    4000,
                    2000,
                    AcquireOrderState.PENDING,
                    BusinessTime.external(CheckoutFixtures.NOW.minusDays(1)),
                    BusinessTime.external(CheckoutFixtures.NOW),
                    2,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null));
    final TaskExecution event = eventWithLease(now.plusSeconds(10));

    private TaskExecution eventWithLease(LocalDateTime leaseUntil) {
        return new TaskExecution(
                "queue",
                OrderSnapshotEvents.DELIVERY_TYPE,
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
                        new TaskExecution("queue", OrderSnapshotEvents.DELIVERY_TYPE, "delivery", "RUNNING", 1, null)));
        when(codec.decode("payload")).thenReturn(snapshot);
        when(client.apply(eq(snapshot), any(Duration.class))).thenAnswer(c -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new ProjectionAckDTO("delivery", "change", "acquire", "order", 2, 2, "APPLIED", true);
        });
    }

    void send() {
        delivery.deliver(event);
    }

    @Test
    void retriesTheOriginalSnapshotAndIdentityWithoutReadingTheCurrentOrder() {
        send();
        send();
        verify(client, times(2)).apply(snapshot, Duration.ofMillis(9_750));
    }

    @Test
    void aLaterProjectionMayAcknowledgeAnOlderSnapshotAsStale() {
        when(client.apply(eq(snapshot), any(Duration.class)))
                .thenReturn(new ProjectionAckDTO("delivery", "change", "acquire", "order", 2, 5, "STALE", true));
        assertDoesNotThrow(this::send);
    }

    @Test
    void wrongDeliveryOrSourceVersionCannotAcknowledgeThisTarget() {
        when(client.apply(eq(snapshot), any(Duration.class)))
                .thenReturn(new ProjectionAckDTO("other", "change", "acquire", "order", 2, 2, "APPLIED", true));
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, this::send).getResultCode());
        when(client.apply(eq(snapshot), any(Duration.class)))
                .thenReturn(new ProjectionAckDTO("delivery", "change", "acquire", "order", 3, 3, "APPLIED", true));
        assertThrows(CommonException.class, this::send);
    }

    @Test
    void unclaimedQueueCannotSend() {
        when(outbox.find("queue"))
                .thenReturn(Optional.of(new TaskExecution(
                        "queue", OrderSnapshotEvents.DELIVERY_TYPE, "delivery", "SUCCEEDED", 1, null)));
        assertThrows(CommonException.class, this::send);
        verifyNoInteractions(client);
    }

    @Test
    void downstreamFailureLeavesTheTargetAvailableForDispatcherRetry() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(client).apply(eq(snapshot), any(Duration.class));
        assertThrows(CommonException.class, this::send);
    }

    @Test
    void outerTransactionCannotContainProjectionNetworkIo() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, this::send).getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(client);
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
