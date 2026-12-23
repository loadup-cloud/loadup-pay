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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.EXECUTION_FENCED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.EXECUTION_PERMIT_INVALID;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INPUT_EXPIRED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.LIMIT_EXCEEDED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.LIMIT_RESERVATION_EXPIRED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.NOT_FOUND;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.PAYMENT_EXPIRED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.commercial.terms.LimitPolicyRefDTO;
import io.github.loadup.contracts.payment.ChannelPaymentWindow;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.contracts.payment.limit.LimitExecutionPermitDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationState;
import io.github.loadup.payment.app.converter.PaymentChannelInputConverter;
import io.github.loadup.payment.app.converter.PaymentControlConverter;
import io.github.loadup.payment.app.converter.PaymentSubmissionConverter;
import io.github.loadup.payment.app.model.PaymentSubmissionTicket;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.app.port.PaymentLimitExecution;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentAttemptGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.gateway.PaymentControlGateway;
import io.github.loadup.payment.domain.gateway.RiskConsultGateway;
import io.github.loadup.payment.domain.model.GateState;
import io.github.loadup.payment.domain.model.NoCollectionEvidence;
import io.github.loadup.payment.domain.model.PaymentAttemptState;
import io.github.loadup.payment.domain.model.RiskDecision;
import io.github.loadup.payment.domain.model.RiskDecisionType;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.domain.model.StoredPaymentAttempt;
import io.github.loadup.payment.execution.error.ChannelResultCodeEnum;
import io.github.loadup.payment.execution.model.ChannelPaymentValidation;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Internal execution seam: remote preparation first, then one irreversible local Y2 claim. */
@Component
public class PaymentSubmissionPreparation {
    private final PaymentAcceptanceGateway payments;
    private final PaymentControlGateway changes;
    private final PaymentAttemptGateway attempts;
    private final PaymentExecutionLocks locks;
    private final PaymentInputAccess inputs;
    private final PaymentLimitExecution limits;
    private final RiskConsultGateway risk;
    private final PaymentAcceptanceCodec codec;
    private final PaymentSubmissionConverter converter;
    private final PaymentControlConverter updates;
    private final PaymentAcceptanceTransactions transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final PaymentEvents events;
    private final PaymentChannelGateway channels;
    private final PaymentChannelInputConverter channelInputs;

    public PaymentSubmissionPreparation(
            PaymentAcceptanceGateway payments,
            PaymentControlGateway changes,
            PaymentAttemptGateway attempts,
            PaymentExecutionLocks locks,
            PaymentInputAccess inputs,
            PaymentLimitExecution limits,
            RiskConsultGateway risk,
            PaymentAcceptanceCodec codec,
            PaymentSubmissionConverter converter,
            PaymentControlConverter updates,
            PaymentAcceptanceTransactions transactions,
            IdGenerator ids,
            Clock clock,
            PaymentEvents events,
            PaymentChannelGateway channels,
            PaymentChannelInputConverter channelInputs) {
        this.payments = payments;
        this.changes = changes;
        this.attempts = attempts;
        this.locks = locks;
        this.inputs = inputs;
        this.limits = limits;
        this.risk = risk;
        this.codec = codec;
        this.converter = converter;
        this.updates = updates;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
        this.events = events;
        this.channels = channels;
        this.channelInputs = channelInputs;
    }

    /**
     * Only the returned in-memory winner may proceed to submit. Missing tickets mean observe/query,
     * never resubmit.
     */
    public Optional<PaymentSubmissionTicket> prepare(String paymentId, String attemptId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        return transactions.guarded(() -> {
            DomainChecks.id(paymentId);
            DomainChecks.id(attemptId);
            var accepted = payments.find(paymentId).orElseThrow(() -> new CommonException(NOT_FOUND));
            var stored = attempts.find(attemptId).orElseThrow(() -> new CommonException(NOT_FOUND));
            requireBinding(accepted, stored);
            if (stored.attempt().state() != PaymentAttemptState.INIT
                    || accepted.payment().state() != PaymentState.PROCESSING) {
                return Optional.empty();
            }
            PaymentExecutionBindings.submittable(accepted, stored);
            var original = codec.decode(accepted);
            var decision = consult(accepted, attemptId);
            if (decision == null) {
                return Optional.empty();
            }
            if (decision.decision() == RiskDecisionType.DENY) {
                rejectUnsubmitted(accepted, attemptId);
                return Optional.empty();
            }
            if (!clock.instant().isBefore(original.payableUntil().toInstant())) {
                rejectUnsubmitted(accepted, attemptId);
                throw new CommonException(PAYMENT_EXPIRED);
            }
            final ChannelPaymentValidation validation;
            try {
                var interaction = inputs.openForPreparation(accepted, attemptId);
                validation = channelInputs.toValidation(stored, original, channelInputs.toInput(interaction));
                channels.validate(validation);
            } catch (CommonException rejected) {
                if (localRejection(rejected)) {
                    rejectUnsubmitted(accepted, attemptId);
                }
                throw rejected;
            }
            final LimitExecutionPermitDTO permit;
            try {
                var reservation = limits.reserve(converter.toReserve(
                        accepted, original.admittedTerms().terms().limits()));
                validateReservation(accepted, original.admittedTerms().terms().limits(), reservation);
                permit = limits.begin(converter.toBegin(stored));
                validatePermit(accepted, stored, permit);
                var observation = limits.verify(converter.toVerify(accepted, permit));
                if (observation == null || !observation.valid() || !"VALID".equals(observation.reasonCode())) {
                    throw new CommonException(EXECUTION_PERMIT_INVALID);
                }
            } catch (CommonException rejected) {
                if (rejected.getResultCode() == LIMIT_EXCEEDED
                        || rejected.getResultCode() == LIMIT_RESERVATION_EXPIRED
                        || rejected.getResultCode() == EXECUTION_FENCED) {
                    rejectUnsubmitted(accepted, attemptId);
                }
                throw rejected;
            }
            String permitHash = codec.checksum(permit.permit());
            try {
                // The permit round trips can consume the entire remaining channel window.
                channels.validate(validation);
                return transactions.writeLocal(() -> {
                    var locked = locks.lock(paymentId, accepted.callerServiceId());
                    var current = attempts.lock(attemptId).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                    requireBinding(locked.payment(), current);
                    if (current.attempt().state() != PaymentAttemptState.INIT) {
                        return Optional.empty();
                    }
                    PaymentExecutionBindings.submittableContext(locked, current);
                    if (!ChannelPaymentWindow.canSubmit(
                            current.attempt().identity().channel(), clock.instant(), original.payableUntil())) {
                        throw new CommonException(PAYMENT_EXPIRED);
                    }
                    inputs.bindToAttempt(locked.payment(), attemptId, now());
                    var started =
                            current.beginSubmission(permit.executionEpoch(), permitHash, current.riskDecision(), now());
                    attempts.update(started, current.rowVersion());
                    return Optional.of(
                            new PaymentSubmissionTicket(paymentId, attemptId, converter.toPrepared(started)));
                });
            } catch (CommonException rejected) {
                if (localRejection(rejected)) {
                    rejectUnsubmitted(accepted, attemptId);
                }
                throw rejected;
            }
        });
    }

    private static boolean localRejection(CommonException failure) {
        var code = failure.getResultCode();
        return code == INPUT_EXPIRED
                || code == PAYMENT_EXPIRED
                || code == ChannelResultCodeEnum.INVALID_ARGUMENT
                || code == ChannelResultCodeEnum.UNSUPPORTED_CAPABILITY
                || code == ChannelResultCodeEnum.CHANNEL_BINDING_MISMATCH;
    }

    private void validateReservation(
            StoredPaymentAcceptance accepted, LimitPolicyRefDTO policy, LimitReservationDTO response) {
        if (response == null
                || response.reservationId() == null
                || response.state() == null
                || !accepted.payment().limitOperationId().equals(response.operationId())
                || !accepted.payment().id().equals(response.paymentId())
                || !policy.policyId().equals(response.policyId())
                || policy.policyVersion() != response.policyVersion()
                || response.initiatedAt() == null
                || !BusinessTime.external(accepted.payment().initiatedAt()).equals(response.initiatedAt())
                || response.version() < 0) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        DomainChecks.id(response.reservationId());
        if (response.state() == LimitReservationState.EXPIRED) {
            throw new CommonException(LIMIT_RESERVATION_EXPIRED);
        }
        if (response.state() == LimitReservationState.RELEASED) {
            throw new CommonException(EXECUTION_FENCED);
        }
        if (response.state() != LimitReservationState.RESERVED && response.state() != LimitReservationState.EXECUTING) {
            throw new CommonException(EXECUTION_PERMIT_INVALID);
        }
    }

    private void validatePermit(
            StoredPaymentAcceptance accepted, StoredPaymentAttempt stored, LimitExecutionPermitDTO permit) {
        if (permit == null
                || !accepted.payment().limitOperationId().equals(permit.operationId())
                || !accepted.payment().id().equals(permit.paymentId())
                || !stored.attempt().id().equals(permit.attemptId())
                || permit.executionEpoch() < 1
                || permit.permit() == null
                || !permit.permit().matches("[0-9a-f]{64}")) {
            throw new CommonException(EXECUTION_PERMIT_INVALID);
        }
    }

    private void requireBinding(StoredPaymentAcceptance accepted, StoredPaymentAttempt stored) {
        var original = codec.decode(accepted);
        PaymentExecutionBindings.route(
                PaymentExecutionBindings.active(accepted, stored),
                original.choice().channel(),
                original.choice().method(),
                original.preparedInputRef());
    }

    private RiskDecision consult(StoredPaymentAcceptance accepted, String attemptId) {
        var registered = transactions.writeLocal(() -> {
            var locked = locks.lock(accepted.payment().id(), accepted.callerServiceId());
            var current = attempts.lock(attemptId).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            requireBinding(locked.payment(), current);
            if (current.attempt().state() != PaymentAttemptState.INIT) {
                return current;
            }
            PaymentExecutionBindings.submittableContext(locked, current);
            if (current.riskConsultationStarted()) {
                return current;
            }
            var started = current.startRiskConsultation();
            attempts.update(started, current.rowVersion());
            return started;
        });
        if (registered.attempt().state() != PaymentAttemptState.INIT) {
            return null;
        }
        if (registered.riskDecision() != null) {
            return registered.riskDecision();
        }
        var decision = risk.consult(converter.toConsultation(accepted, registered));
        if (decision == null) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        return transactions
                .writeLocal(() -> {
                    var locked = locks.lock(accepted.payment().id(), accepted.callerServiceId());
                    var current = attempts.lock(attemptId).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                    requireBinding(locked.payment(), current);
                    if (current.attempt().state() != PaymentAttemptState.INIT
                            || locked.payment().payment().state() != PaymentState.PROCESSING) {
                        return Optional.<RiskDecision>empty();
                    }
                    PaymentExecutionBindings.submittableContext(locked, current);
                    if (current.riskDecision() == null) {
                        attempts.update(current.recordRiskDecision(decision), current.rowVersion());
                        return Optional.of(decision);
                    }
                    if (!current.riskDecision().equals(decision)) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    return Optional.of(current.riskDecision());
                })
                .orElse(null);
    }

    private void rejectUnsubmitted(StoredPaymentAcceptance original, String attemptId) {
        transactions.writeLocal(() -> {
            var locked = locks.lock(original.payment().id(), original.callerServiceId());
            var current = attempts.lock(attemptId).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            requireBinding(locked.payment(), current);
            if (current.attempt().state() != PaymentAttemptState.INIT) {
                return false;
            }
            var order = locked.payment().payment();
            if (order.state() != PaymentState.PROCESSING && order.state() != PaymentState.CLOSING) {
                return false;
            }
            PaymentExecutionBindings.closableContext(locked, current);
            String evidence = ids.generate();
            var gate = locked.gate();
            if (gate.gate().state() != GateState.FENCED) {
                var fenced = updates.withGate(
                        gate, gate.gate().fence(Math.max(1, gate.gate().fenceEpoch())));
                changes.updateGate(fenced, gate.rowVersion());
            }
            var closed = current.closeBeforeSubmission(evidence);
            attempts.update(closed, current.rowVersion());
            var proof = new NoCollectionEvidence(evidence, order.id(), true);
            var failed = order.state() == PaymentState.CLOSING ? order.close(proof) : order.fail(proof);
            changes.updatePayment(updates.withPayment(locked.payment(), failed, evidence), order.version());
            events.publish(updates.withPayment(locked.payment(), failed, evidence), true, now());
            return true;
        });
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }
}
