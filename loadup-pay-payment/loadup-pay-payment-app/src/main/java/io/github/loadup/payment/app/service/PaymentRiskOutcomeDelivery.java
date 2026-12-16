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
import io.github.loadup.payment.app.converter.PaymentOutcomeDeliveryConverter;
import io.github.loadup.payment.app.converter.PaymentSubmissionConverter;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.app.port.OutboundCallDeadline;
import io.github.loadup.payment.domain.gateway.RiskConsultGateway;
import io.github.loadup.payment.domain.gateway.RiskOutcomeGateway;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

/** Delivers payment risk outcomes. */
@Component
public class PaymentRiskOutcomeDelivery {
    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);
    private final PaymentOutcomeDeliverySupport support;
    private final PaymentOutcomeDeliveryConverter converter;
    private final PaymentSubmissionConverter consultations;
    private final RiskOutcomeGateway risk;
    private final RiskConsultGateway riskConsult;
    private final OutboundCallDeadline deadline;
    private final Clock clock;

    public PaymentRiskOutcomeDelivery(
            PaymentOutcomeDeliverySupport support,
            PaymentOutcomeDeliveryConverter converter,
            PaymentSubmissionConverter consultations,
            RiskOutcomeGateway risk,
            RiskConsultGateway riskConsult,
            OutboundCallDeadline deadline,
            Clock clock) {
        this.support = support;
        this.converter = converter;
        this.consultations = consultations;
        this.risk = risk;
        this.riskConsult = riskConsult;
        this.deadline = deadline;
        this.clock = clock;
    }

    public void deliver(TaskExecution event) {
        var snapshot = support.load(event, PaymentDeliveryRoutes.RISK);
        var budget = leaseBudget(event);
        var attempt = snapshot.attempt();
        if (attempt == null || !attempt.riskConsultationStarted()) {
            return;
        }
        var consultation = consultations.toConsultation(snapshot.payment(), attempt);
        deadline.within(budget, () -> {
            var decision = attempt.riskDecision();
            if (decision == null) {
                // Recover an in-flight consultation using the same provider idempotency key.
                decision = riskConsult.consult(consultation);
                if (decision == null) {
                    throw new CommonException(DEPENDENCY_UNAVAILABLE);
                }
            }
            var outcome = converter.toRisk(
                    snapshot.envelope().businessEventId(),
                    consultation,
                    decision,
                    snapshot.payment().payment().state(),
                    snapshot.payment().payment().version(),
                    snapshot.payment().terminalEvidenceId());
            risk.confirm(outcome); // Outside the local transaction; provider failures retain the queued delivery.
            return null;
        });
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
