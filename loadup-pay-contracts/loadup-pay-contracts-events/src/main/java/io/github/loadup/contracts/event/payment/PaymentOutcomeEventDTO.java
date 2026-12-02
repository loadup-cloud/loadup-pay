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
package io.github.loadup.contracts.event.payment;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.event.BusinessEventTypes;
import io.github.loadup.contracts.event.FrozenEventTypes;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentState;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;

public record PaymentOutcomeEventDTO(
        @Schema(description = "Payment id") String paymentId,
        @Schema(description = "Order id") String orderId,
        @Schema(description = "Allocation id") String allocationId,
        @Schema(description = "Operation id") String operationId,
        @Schema(description = "Payee merchant id") String payeeMerchantId,
        @Schema(description = "Amount minor") long amountMinor,
        @Schema(description = "Currency") String currency,
        @Schema(description = "State") PaymentState state,
        @Schema(description = "Payment version") long paymentVersion,
        @Schema(description = "Evidence id") String evidenceId,
        @Schema(description = "Execution fenced") boolean executionFenced,
        @JsonInclude(JsonInclude.Include.NON_NULL) PaymentFinancialEvidence financialEvidence) {
    public PaymentOutcomeEventDTO {
        if (financialEvidence != null) {
            DomainViolation.require(
                    financialEvidence.paymentId().equals(paymentId)
                            && financialEvidence.orderId().equals(orderId)
                            && financialEvidence.allocationId().equals(allocationId)
                            && financialEvidence.operationId().equals(operationId)
                            && financialEvidence.payeeMerchantId().equals(payeeMerchantId)
                            && financialEvidence.amountMinor() == amountMinor
                            && financialEvidence.currency().equals(currency)
                            && financialEvidence.state() == state
                            && financialEvidence.paymentVersion() == paymentVersion
                            && financialEvidence.terminalEvidenceId().equals(evidenceId)
                            && financialEvidence.executionFenced() == executionFenced,
                    DomainViolation.Reason.CONFLICT);
        }
        DomainChecks.id(paymentId);
        DomainChecks.id(orderId);
        DomainChecks.id(allocationId);
        DomainChecks.id(operationId);
        DomainChecks.id(payeeMerchantId);
        DomainViolation.require(
                amountMinor > 0 && paymentVersion > 0 && state != null, DomainViolation.Reason.INVALID_ARGUMENT);
        PaymentAmounts.cnyAmount(amountMinor, currency);
        if (state == PaymentState.SUCCEEDED || state == PaymentState.FAILED || state == PaymentState.CLOSED) {
            DomainChecks.id(evidenceId);
        }
        if (state == PaymentState.FAILED || state == PaymentState.CLOSED) {
            DomainViolation.require(executionFenced, DomainViolation.Reason.OUTCOME_UNKNOWN);
        }
    }

    public void requireEnvelope(EventEnvelope<?> envelope) {
        DomainViolation.require(equals(envelope.data()), DomainViolation.Reason.CONFLICT);
        if (financialEvidence != null) {
            envelope.requireSource(BusinessEventTypes.PAYMENT_FINANCIAL, "payment", paymentId, paymentVersion);
            return;
        }
        FrozenEventTypes.requireSource(
                envelope,
                BusinessEventTypes.PAYMENT_OUTCOME,
                "payment",
                paymentId,
                paymentVersion,
                "pay.payment.outcome.acquire.v1",
                "pay.payment.outcome.limit.v1",
                "pay.payment.outcome.risk.v1");
    }

    public PaymentOutcomeEventDTO withFinancialEvidence(PaymentFinancialEvidence evidence) {
        return new PaymentOutcomeEventDTO(
                paymentId,
                orderId,
                allocationId,
                operationId,
                payeeMerchantId,
                amountMinor,
                currency,
                state,
                paymentVersion,
                evidenceId,
                executionFenced,
                Objects.requireNonNull(evidence));
    }

    public PaymentOutcomeEventDTO withoutFinancialEvidence() {
        return new PaymentOutcomeEventDTO(
                paymentId,
                orderId,
                allocationId,
                operationId,
                payeeMerchantId,
                amountMinor,
                currency,
                state,
                paymentVersion,
                evidenceId,
                executionFenced,
                null);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
