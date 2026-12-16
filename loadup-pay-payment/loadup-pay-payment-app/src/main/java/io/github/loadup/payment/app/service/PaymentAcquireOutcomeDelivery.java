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

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.app.port.PaymentAcquireClient;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

/** Delivers payment outcomes to the acquire service. */
@Component
public class PaymentAcquireOutcomeDelivery {
    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);
    private final PaymentOutcomeDeliverySupport support;
    private final PaymentAcquireClient acquire;
    private final Clock clock;

    public PaymentAcquireOutcomeDelivery(
            PaymentOutcomeDeliverySupport support, PaymentAcquireClient acquire, Clock clock) {
        this.support = support;
        this.acquire = acquire;
        this.clock = clock;
    }

    public void deliver(TaskExecution event) {
        var snapshot = support.load(event, PaymentDeliveryRoutes.ACQUIRE);
        var envelope = snapshot.envelope();
        var ack = acquire.accept(envelope, leaseBudget(event));
        if (ack == null
                || !ack.accepted()
                || !envelope.deliveryId().equals(ack.deliveryId())
                || !envelope.businessEventId().equals(ack.businessEventId())
                || !envelope.aggregateId().equals(ack.paymentId())
                || envelope.aggregateVersion() != ack.paymentVersion()
                || !envelope.data().evidenceId().equals(ack.evidenceId())
                || ack.orderVersion() < 0) {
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
