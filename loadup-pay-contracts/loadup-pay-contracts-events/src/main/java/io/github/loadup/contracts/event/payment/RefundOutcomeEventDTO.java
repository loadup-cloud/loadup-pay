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
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;

/**
 * Refund outcome delivered to refund subscribers.
 *
 * <p>Succeeded and failed outcomes require an evidence id; a succeeded refund also requires the
 * cumulative refunded amount to cover this refund. When financial evidence is present it must
 * agree with the top-level fields, and only succeeded outcomes carry it.
 *
 * @param refundId refund id
 * @param refundRequestId refund request id
 * @param paymentId payment id
 * @param orderId order id
 * @param operationId operation id that produced the outcome
 * @param payeeMerchantId payee merchant id
 * @param amountMinor refunded amount in CNY minor units
 * @param currency currency code
 * @param state refund state
 * @param refundVersion monotonic refund version
 * @param cumulativePaymentRefundedMinor total refunded amount for the payment after this refund
 * @param evidenceId terminal evidence id; required for succeeded and failed states
 * @param financialEvidence optional financial evidence that must match the top-level fields
 */
public record RefundOutcomeEventDTO(
        @Schema(description = "Refund id") String refundId,
        @Schema(description = "Refund request id") String refundRequestId,
        @Schema(description = "Payment id") String paymentId,
        @Schema(description = "Order id") String orderId,
        @Schema(description = "Operation id") String operationId,
        @Schema(description = "Payee merchant id") String payeeMerchantId,
        @Schema(description = "Amount minor") long amountMinor,
        @Schema(description = "Currency") String currency,
        @Schema(description = "State") RefundState state,
        @Schema(description = "Refund version") long refundVersion,

        @Schema(description = "Cumulative payment refunded minor")
        long cumulativePaymentRefundedMinor,

        @Schema(description = "Evidence id") String evidenceId,
        @JsonInclude(JsonInclude.Include.NON_NULL) RefundFinancialEvidence financialEvidence) {
    public RefundOutcomeEventDTO {
        if (financialEvidence != null) {
            DomainViolation.require(
                    financialEvidence.refundId().equals(refundId)
                            && financialEvidence.refundRequestId().equals(refundRequestId)
                            && financialEvidence.refundVersion() == refundVersion
                            && financialEvidence.refundEvidenceId().equals(evidenceId)
                            && financialEvidence.amountMinor() == amountMinor
                            && financialEvidence.cumulativePaymentRefundedMinor() == cumulativePaymentRefundedMinor
                            && financialEvidence.payment().paymentId().equals(paymentId)
                            && financialEvidence.payment().orderId().equals(orderId)
                            && financialEvidence.payment().operationId().equals(operationId)
                            && financialEvidence.payment().payeeMerchantId().equals(payeeMerchantId)
                            && financialEvidence.payment().currency().equals(currency)
                            && state == RefundState.SUCCEEDED,
                    DomainViolation.Reason.CONFLICT);
        }
        DomainChecks.id(refundId);
        DomainChecks.id(refundRequestId);
        DomainChecks.id(paymentId);
        DomainChecks.id(orderId);
        DomainChecks.id(operationId);
        DomainChecks.id(payeeMerchantId);
        DomainViolation.require(
                amountMinor > 0 && refundVersion > 0 && state != null && cumulativePaymentRefundedMinor >= 0,
                DomainViolation.Reason.INVALID_ARGUMENT);
        PaymentAmounts.cnyAmount(amountMinor, currency);
        if (state == RefundState.SUCCEEDED || state == RefundState.FAILED) {
            DomainChecks.id(evidenceId);
        }
        if (state == RefundState.SUCCEEDED) {
            DomainViolation.require(cumulativePaymentRefundedMinor >= amountMinor, DomainViolation.Reason.CONFLICT);
        }
    }

    /**
     * Verifies that the envelope carries this event and an accepted source for the outcome type.
     *
     * @param envelope envelope to verify
     */
    public void requireEnvelope(EventEnvelope<?> envelope) {
        DomainViolation.require(equals(envelope.data()), DomainViolation.Reason.CONFLICT);
        if (financialEvidence != null) {
            envelope.requireSource(BusinessEventTypes.REFUND_FINANCIAL, "payment", refundId, refundVersion);
            return;
        }
        FrozenEventTypes.requireSource(
                envelope,
                BusinessEventTypes.REFUND_OUTCOME,
                "payment",
                refundId,
                refundVersion,
                "pay.payment.refund.limit.v1");
    }

    /**
     * Returns a copy of this event carrying the given financial evidence.
     *
     * @param evidence financial evidence that must match this event's identity and amounts
     * @return a copy with financial evidence attached
     */
    public RefundOutcomeEventDTO withFinancialEvidence(RefundFinancialEvidence evidence) {
        return new RefundOutcomeEventDTO(
                refundId,
                refundRequestId,
                paymentId,
                orderId,
                operationId,
                payeeMerchantId,
                amountMinor,
                currency,
                state,
                refundVersion,
                cumulativePaymentRefundedMinor,
                evidenceId,
                Objects.requireNonNull(evidence));
    }

    /**
     * Returns a copy of this event without financial evidence.
     *
     * @return a copy without financial evidence
     */
    public RefundOutcomeEventDTO withoutFinancialEvidence() {
        return new RefundOutcomeEventDTO(
                refundId,
                refundRequestId,
                paymentId,
                orderId,
                operationId,
                payeeMerchantId,
                amountMinor,
                currency,
                state,
                refundVersion,
                cumulativePaymentRefundedMinor,
                evidenceId,
                null);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
