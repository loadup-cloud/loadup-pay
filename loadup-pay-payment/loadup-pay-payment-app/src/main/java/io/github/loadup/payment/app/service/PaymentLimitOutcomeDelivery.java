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
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.contracts.payment.limit.LimitReservationDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationState;
import io.github.loadup.payment.app.converter.PaymentOutcomeDeliveryConverter;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.app.model.PaymentDeliverySnapshot;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.app.port.PaymentLimitSettlement;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

/** Delivers payment limit outcomes to the limit center. */
@Component
public class PaymentLimitOutcomeDelivery {
    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);
    private final PaymentOutcomeDeliverySupport support;
    private final PaymentLimitSettlement limits;
    private final PaymentAcceptanceCodec intents;
    private final PaymentOutcomeDeliveryConverter converter;
    private final Clock clock;

    public PaymentLimitOutcomeDelivery(
            PaymentOutcomeDeliverySupport support,
            PaymentLimitSettlement limits,
            PaymentAcceptanceCodec intents,
            PaymentOutcomeDeliveryConverter converter,
            Clock clock) {
        this.support = support;
        this.limits = limits;
        this.intents = intents;
        this.converter = converter;
        this.clock = clock;
    }

    public void deliver(TaskExecution event) {
        var snapshot = support.load(event, PaymentDeliveryRoutes.LIMIT); // All local locks are released on return.
        var budget = leaseBudget(event);
        var payment = snapshot.payment();
        var envelope = snapshot.envelope();
        if (payment.payment().state() == PaymentState.SUCCEEDED) {
            var ack = limits.confirm(
                    converter.toConfirm(
                            payment,
                            envelope.businessEventId(),
                            snapshot.succeededAt(),
                            envelope.data().financialEvidence()),
                    budget);
            reservation(snapshot, ack);
            if (ack.state() != LimitReservationState.CONFIRMED) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
        } else {
            var ack = limits.release(
                    converter.toRelease(
                            payment, envelope.businessEventId(), envelope.data().financialEvidence()),
                    budget);
            if (ack == null
                    || !ack.fenced()
                    || !payment.payment().id().equals(ack.paymentId())
                    || !payment.payment().limitOperationId().equals(ack.operationId())
                    || payment.payment().version() != ack.paymentVersion()
                    || !payment.terminalEvidenceId().equals(ack.noCollectionEvidenceId())) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
            if (ack.reservation() != null) {
                reservation(snapshot, ack.reservation());
                if (ack.reservation().state() != LimitReservationState.RELEASED
                        && ack.reservation().state() != LimitReservationState.EXPIRED) {
                    throw new CommonException(DEPENDENCY_UNAVAILABLE);
                }
            }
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

    private void reservation(PaymentDeliverySnapshot snapshot, LimitReservationDTO ack) {
        var source = snapshot.payment().payment();
        var policy = intents.decode(snapshot.payment()).admittedTerms().terms().limits();
        if (ack == null
                || ack.reservationId() == null
                || ack.reservationId().isBlank()
                || ack.state() == null
                || ack.version() < 1
                || !source.limitOperationId().equals(ack.operationId())
                || !source.id().equals(ack.paymentId())
                || !policy.policyId().equals(ack.policyId())
                || policy.policyVersion() != ack.policyVersion()
                || !BusinessTime.external(source.initiatedAt()).equals(ack.initiatedAt())) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
    }
}
