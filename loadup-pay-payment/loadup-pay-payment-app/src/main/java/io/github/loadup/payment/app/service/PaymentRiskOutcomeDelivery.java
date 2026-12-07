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

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.payment.app.converter.PaymentOutcomeDeliveryConverter;
import io.github.loadup.payment.app.converter.PaymentSubmissionConverter;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.domain.gateway.RiskConsultGateway;
import io.github.loadup.payment.domain.gateway.RiskOutcomeGateway;
import org.springframework.stereotype.Component;

/** Delivers payment risk outcomes. */
@Component
public class PaymentRiskOutcomeDelivery {
    private final PaymentOutcomeDeliverySupport support;
    private final PaymentOutcomeDeliveryConverter converter;
    private final PaymentSubmissionConverter consultations;
    private final RiskOutcomeGateway risk;
    private final RiskConsultGateway riskConsult;

    public PaymentRiskOutcomeDelivery(
            PaymentOutcomeDeliverySupport support,
            PaymentOutcomeDeliveryConverter converter,
            PaymentSubmissionConverter consultations,
            RiskOutcomeGateway risk,
            RiskConsultGateway riskConsult) {
        this.support = support;
        this.converter = converter;
        this.consultations = consultations;
        this.risk = risk;
        this.riskConsult = riskConsult;
    }

    public void deliver(TaskExecution event) {
        var snapshot = support.load(event, PaymentDeliveryRoutes.RISK);
        var attempt = snapshot.attempt();
        if (attempt == null || !attempt.riskConsultationStarted()) {
            return;
        }
        var consultation = consultations.toConsultation(snapshot.payment(), attempt);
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
    }
}
