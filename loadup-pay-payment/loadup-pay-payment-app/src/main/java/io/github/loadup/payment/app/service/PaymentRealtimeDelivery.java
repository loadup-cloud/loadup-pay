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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.app.port.PaymentRealtimeClient;
import io.github.loadup.payment.app.port.PaymentSnapshotEnvelopeCodec;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Complete source snapshots are delivered independently; no source lookup or downstream read
 * participates in Y3.
 */
@Component
public class PaymentRealtimeDelivery {
    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);
    private final TaskTemplate outbox;
    private final PaymentSnapshotEnvelopeCodec codec;
    private final PaymentRealtimeClient client;
    private final Clock clock;

    public PaymentRealtimeDelivery(
            TaskTemplate outbox, PaymentSnapshotEnvelopeCodec codec, PaymentRealtimeClient client, Clock clock) {
        this.outbox = outbox;
        this.codec = codec;
        this.client = client;
        this.clock = clock;
    }

    public void deliver(TaskExecution event) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        if (event == null || !PaymentDeliveryRoutes.REALTIME.equals(event.taskType())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var row = outbox.find(event.id()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        if (!row.id().equals(event.id())
                || !row.taskType().equals(PaymentDeliveryRoutes.REALTIME)
                || !row.bizId().equals(event.bizId())
                || row.status() != TaskStatus.RUNNING) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var envelope = codec.decode(event.payload());
        if (!envelope.deliveryId().equals(row.bizId())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var ack = client.apply(envelope, leaseBudget(event));
        if (ack == null
                || !ack.accepted()
                || !envelope.deliveryId().equals(ack.deliveryId())
                || !envelope.businessEventId().equals(ack.businessEventId())
                || !envelope.producer().equals(ack.producer())
                || !envelope.aggregateId().equals(ack.aggregateId())
                || ack.sourceVersion() != envelope.aggregateVersion()
                || ack.projectedVersion() < ack.sourceVersion()
                || ack.disposition() == null
                || !Set.of("APPLIED", "DUPLICATE", "STALE").contains(ack.disposition())) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
    }

    private Duration leaseBudget(TaskExecution event) {
        if (event.leaseUntil() == null) {
            throw new CommonException(INVALID_STATE);
        }
        var remainingLease = Duration.between(now(), event.leaseUntil());
        if (remainingLease.compareTo(LEASE_COMMIT_RESERVE) <= 0) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        return remainingLease.minus(LEASE_COMMIT_RESERVE);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }
}
