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
package io.github.loadup.payment.domain.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.payment.PaymentState;
import java.util.Objects;

/**
 * Risk outcome that moves an attempt out of risk consultation.
 *
 * @param businessEventId originating business event id
 * @param consultation risk consultation that was decided
 * @param decision risk decision
 * @param paymentState payment state after the decision
 * @param sourceVersion source version of the outcome
 * @param evidenceId outcome evidence id
 */
public record RiskOutcome(
        String businessEventId,
        RiskConsultation consultation,
        RiskDecision decision,
        PaymentState paymentState,
        long sourceVersion,
        String evidenceId) {
    public RiskOutcome {
        DomainChecks.id(businessEventId);
        DomainChecks.id(evidenceId);
        Objects.requireNonNull(consultation);
        Objects.requireNonNull(decision);
        Objects.requireNonNull(paymentState);
        require(
                sourceVersion > 0
                        && (paymentState == PaymentState.SUCCEEDED
                                || paymentState == PaymentState.FAILED
                                || paymentState == PaymentState.CLOSED),
                INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
