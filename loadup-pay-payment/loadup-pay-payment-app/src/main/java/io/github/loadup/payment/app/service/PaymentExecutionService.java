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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.CHANNEL_BINDING_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.EXECUTION_FENCED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INPUT_EXPIRED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.LIMIT_EXCEEDED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.LIMIT_RESERVATION_EXPIRED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.NOT_FOUND;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.OUTCOME_UNKNOWN;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.PAYMENT_EXPIRED;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.ROUTING_PROFILE_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.ChannelPaymentWindow;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.converter.PaymentControlConverter;
import io.github.loadup.payment.app.converter.PaymentSubmissionConverter;
import io.github.loadup.payment.app.model.PaymentResultApplication;
import io.github.loadup.payment.app.model.PaymentSubmissionTicket;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentActionGateway;
import io.github.loadup.payment.domain.gateway.PaymentAttemptGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.gateway.PaymentControlGateway;
import io.github.loadup.payment.domain.model.GateState;
import io.github.loadup.payment.domain.model.NoCollectionEvidence;
import io.github.loadup.payment.domain.model.PaymentAttemptState;
import io.github.loadup.payment.domain.model.PaymentReceiptDisposition;
import io.github.loadup.payment.domain.model.StoredPaymentAttempt;
import io.github.loadup.payment.execution.error.ChannelResultCodeEnum;
import io.github.loadup.payment.execution.error.ChannelSubmissionRejected;
import io.github.loadup.payment.execution.model.AlipayH5ChannelAction;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.WechatCodepaySignal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Durable state decides query versus first submit; a task claim never grants a debit retry. */
@Service
public class PaymentExecutionService {
    // Allow the original network call and its action transaction to finish after Y2.
    private static final Duration WECHAT_ACTION_GRACE = Duration.ofMinutes(1);

    private final PaymentAcceptanceGateway payments;
    private final PaymentAttemptGateway attempts;
    private final PaymentActionGateway actions;
    private final PaymentControlGateway changes;
    private final PaymentExecutionLocks locks;
    private final PaymentInitialAttemptService initial;
    private final PaymentSubmissionPreparation submission;
    private final PaymentChannelGateway channels;
    private final PaymentResultService results;
    private final PaymentCloseService closing;
    private final PaymentAcceptanceCodec codec;
    private final PaymentControlConverter updates;
    private final PaymentEvents events;
    private final PaymentAcceptanceTransactions transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final PaymentSubmissionConverter conversions;

    public PaymentExecutionService(
            PaymentAcceptanceGateway payments,
            PaymentAttemptGateway attempts,
            PaymentActionGateway actions,
            PaymentControlGateway changes,
            PaymentExecutionLocks locks,
            PaymentInitialAttemptService initial,
            PaymentSubmissionPreparation submission,
            PaymentChannelGateway channels,
            PaymentResultService results,
            PaymentCloseService closing,
            PaymentAcceptanceCodec codec,
            PaymentControlConverter updates,
            PaymentEvents events,
            PaymentAcceptanceTransactions transactions,
            IdGenerator ids,
            Clock clock,
            PaymentSubmissionConverter conversions) {
        this.payments = payments;
        this.attempts = attempts;
        this.actions = actions;
        this.changes = changes;
        this.locks = locks;
        this.initial = initial;
        this.submission = submission;
        this.channels = channels;
        this.results = results;
        this.closing = closing;
        this.codec = codec;
        this.updates = updates;
        this.events = events;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
        this.conversions = conversions;
    }

    static boolean terminal(PaymentState state) {
        return state == PaymentState.SUCCEEDED || state == PaymentState.FAILED || state == PaymentState.CLOSED;
    }

    public void progress(String paymentId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        DomainChecks.id(paymentId);
        transactions.guarded(() -> {
            final Optional<Work> pending;
            try {
                pending = snapshot(paymentId, false);
            } catch (CommonException rejected) {
                if (!initialRejection(rejected)) {
                    throw rejected;
                }
                snapshot(paymentId, true);
                return true;
            }
            if (pending.isEmpty()) {
                return true;
            }
            var work = pending.get();
            if (work.attempt().attempt().state() == PaymentAttemptState.INIT) {
                final Optional<PaymentSubmissionTicket> ticket;
                try {
                    ticket = submission.prepare(
                            paymentId, work.attempt().attempt().id());
                } catch (CommonException rejected) {
                    if (initialRejection(rejected)
                            || rejected.getResultCode() == LIMIT_EXCEEDED
                            || rejected.getResultCode() == LIMIT_RESERVATION_EXPIRED
                            || rejected.getResultCode() == EXECUTION_FENCED
                            || rejected.getResultCode() == ChannelResultCodeEnum.INVALID_ARGUMENT
                            || rejected.getResultCode() == ChannelResultCodeEnum.UNSUPPORTED_CAPABILITY
                            || rejected.getResultCode() == ChannelResultCodeEnum.CHANNEL_BINDING_MISMATCH) {
                        snapshot(paymentId, true);
                        return true;
                    }
                    throw rejected;
                }
                if (ticket.isEmpty()) {
                    return true;
                }
                // This in-memory Y2 winner is consumed exactly once, even when the response or Y3
                // commit is lost.
                var prepared = ticket.get().payment();
                final ChannelPaymentSubmission response;
                try {
                    response = channels.submit(prepared);
                } catch (ChannelSubmissionRejected local) {
                    // Only the live Y2 winner can attest that the transport was never called.
                    snapshot(paymentId, true, ticket.get());
                    return true;
                }
                var applied = results.recordSubmission(prepared, response);
                if (applied.disposition() == PaymentReceiptDisposition.CONFLICT) {
                    throw new CommonException(OUTCOME_UNKNOWN);
                }
                if (WechatCodepaySignal.paidSignal(response.observation())) {
                    var target =
                            ChannelPaymentTarget.forQuery(prepared.identity(), prepared.amount(), prepared.method());
                    var checked = channels.query(target);
                    if (checked == null
                            || checked.source() != PaymentObservation.Source.QUERY_RESPONSE
                            || !target.identity().equals(checked.identity())
                            || !target.amount().equals(checked.amount())) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    if (results.record(checked).disposition() == PaymentReceiptDisposition.CONFLICT) {
                        throw new CommonException(OUTCOME_UNKNOWN);
                    }
                }
            } else if (work.restoreLocalH5()) {
                var prepared = conversions.toPrepared(work.attempt());
                var restored = channels.restoreAlipayH5Action(prepared);
                if (restored == null
                        || restored.observation() != null
                        || !(restored.action() instanceof AlipayH5ChannelAction)) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                results.recordSubmission(prepared, restored);
            } else {
                var attempt = work.attempt().attempt();
                if (attempt.state() != PaymentAttemptState.SUBMITTING
                        && attempt.state() != PaymentAttemptState.PENDING
                        && attempt.state() != PaymentAttemptState.UNKNOWN) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                final PaymentResultApplication applied;
                if (work.closing()) {
                    applied = closing.close(work.attempt(), work.payableUntil());
                } else {
                    var recovery = conversions.toRecovery(work.attempt(), work.payableUntil());
                    applied = results.recordRecovery(recovery, channels.recover(recovery));
                }
                if (applied.disposition() == PaymentReceiptDisposition.CONFLICT) {
                    throw new CommonException(OUTCOME_UNKNOWN);
                }
            }
            return true;
        });
    }

    private Optional<Work> snapshot(String paymentId, boolean rejectUnsubmitted) {
        return snapshot(paymentId, rejectUnsubmitted, null);
    }

    private Optional<Work> snapshot(
            String paymentId, boolean rejectUnsubmitted, PaymentSubmissionTicket rejectedTicket) {
        return transactions.writeLocal(() -> {
            var found = payments.find(paymentId).orElseThrow(() -> new CommonException(NOT_FOUND));
            var locked = locks.lock(paymentId, found.callerServiceId());
            var accepted = locked.payment();
            var order = accepted.payment();
            if (terminal(order.state())) {
                return Optional.empty();
            }
            var stored = order.activeAttemptId() == null
                    ? null
                    : attempts.lock(order.activeAttemptId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            if (stored != null) {
                PaymentExecutionBindings.activeContext(locked, stored);
            }
            boolean neverSubmitted = stored == null
                    ? order.state() == PaymentState.INIT && order.version() == 0
                    : stored.attempt().state() == PaymentAttemptState.INIT
                            && stored.attempt().executionEpoch() == 0;
            // A preflight loser cannot cancel a concurrent winner. After Y2 only the exact
            // in-memory ticket may report that it failed before transport.
            if (rejectedTicket != null) {
                if (stored == null
                        || stored.attempt().state() != PaymentAttemptState.SUBMITTING
                        || !paymentId.equals(rejectedTicket.paymentId())
                        || !stored.attempt().id().equals(rejectedTicket.attemptId())
                        || !conversions.toPrepared(stored).equals(rejectedTicket.payment())
                        || actions.find(stored.attempt().id()).isPresent()) {
                    return Optional.empty();
                }
            } else if (rejectUnsubmitted && !neverSubmitted) {
                return Optional.empty();
            }
            var payableUntil = codec.decode(accepted).payableUntil();
            var instant = clock.instant();
            boolean closing = order.state() == PaymentState.CLOSING
                    || locked.parent().gate().state() == GateState.FENCED
                    || locked.gate().gate().state() == GateState.FENCED
                    || !instant.isBefore(payableUntil.toInstant())
                    || (!rejectUnsubmitted && needsWechatClose(stored, payableUntil, instant));
            // Alipay H5 only signs a URL locally. Under the payment lock, a missing action
            // proves the URL never became visible to a payer, even after the submission marker.
            boolean unexposedH5 = stored != null
                    && stored.attempt().executionEpoch() > 0
                    && stored.attempt().binding().channel() == PaymentBrand.ALIPAY
                    && stored.attempt().binding().accessMode() == AccessMode.DIRECT
                    && stored.attempt().method() == PaymentMethod.H5
                    && actions.find(stored.attempt().id()).isEmpty();
            if (unexposedH5 && ChannelPaymentWindow.tooLateToSubmit(clock.instant(), payableUntil)) {
                closing = true;
            }
            if (closing || rejectUnsubmitted) {
                if (stored != null) {
                    PaymentExecutionBindings.closableContext(locked, stored);
                }
                var gate = locked.gate();
                if (gate.gate().state() != GateState.FENCED) {
                    changes.updateGate(
                            updates.withGate(
                                    gate,
                                    gate.gate().fence(Math.max(1, gate.gate().fenceEpoch()))),
                            gate.rowVersion());
                }
                var nextOrder = closing ? order.requestClose() : order;
                String evidence = null;
                if (neverSubmitted) {
                    evidence = ids.generate();
                    if (stored != null) {
                        attempts.update(stored.closeBeforeSubmission(evidence), stored.rowVersion());
                    }
                } else if (rejectedTicket != null || unexposedH5 && closing) {
                    evidence = ids.generate();
                    var attempt = stored.attempt();
                    var outcome = new ChannelPaymentOutcome(
                            ChannelPaymentOutcome.Kind.NO_COLLECTION, attempt.identity(), attempt.amount(), evidence);
                    attempts.update(stored.applyOutcome(outcome, true), stored.rowVersion());
                } else if (stored != null && stored.attempt().canSafelyReplace()) {
                    evidence = stored.attempt().noCollectionEvidenceId();
                }
                if (evidence != null) {
                    var proof = new NoCollectionEvidence(evidence, paymentId, true);
                    nextOrder = closing ? nextOrder.close(proof) : nextOrder.fail(proof);
                } else if (stored == null) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                var updated = updates.withPayment(
                        accepted, nextOrder, evidence == null ? accepted.terminalEvidenceId() : evidence);
                if (nextOrder.version() != order.version()) {
                    changes.updatePayment(updated, order.version());
                    if (!terminal(nextOrder.state())) {
                        events.publishSnapshot(updated, now());
                    }
                }
                if (terminal(nextOrder.state())) {
                    events.publish(updated, true, now());
                    return Optional.empty();
                }
                return Optional.of(new Work(stored, true, payableUntil, false));
            }
            if (stored == null) {
                String requestKey = "initial/" + paymentId;
                // The original complete request digest already binds tenant, caller and frozen payment
                // parameters.
                var updated = initial.create(
                        accepted, requestKey, codec.checksum("payment-initial:" + accepted.requestDigest()));
                stored = attempts.lock(updated.payment().activeAttemptId())
                        .orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                PaymentExecutionBindings.activeContext(
                        PaymentExecutionBindings.locked(updated, locked.parent(), locked.gate()), stored);
            }
            return Optional.of(new Work(stored, false, payableUntil, unexposedH5));
        });
    }

    private boolean needsWechatClose(StoredPaymentAttempt stored, OffsetDateTime payableUntil, Instant now) {
        if (stored == null || stored.submissionStartedAt() == null) {
            return false;
        }
        var attempt = stored.attempt();
        if (attempt.binding().channel() != PaymentBrand.WECHAT) {
            return false;
        }
        var submitted = stored.submissionStartedAt().atZone(clock.getZone()).toInstant();
        if (attempt.method() == PaymentMethod.PAYMENT_CODE) {
            return !now.isBefore(submitted.plus(PaymentCloseService.WECHAT_CODEPAY_WAIT));
        }
        if (attempt.method() != PaymentMethod.H5 && attempt.method() != PaymentMethod.JSAPI) {
            return false;
        }
        // The execution lock serializes this check and fencing with action publication.
        // A missing or expired action authorizes a query/close only, never a local release.
        var action = actions.find(attempt.id());
        if (action.isPresent()) {
            return !PaymentExecutionBindings.actionAvailable(stored, action.get(), payableUntil, now);
        }
        return !now.isBefore(submitted.plus(WECHAT_ACTION_GRACE));
    }

    private boolean initialRejection(CommonException rejected) {
        var code = rejected.getResultCode();
        return code == INPUT_EXPIRED
                || code == PAYMENT_EXPIRED
                || code == CHANNEL_BINDING_UNAVAILABLE
                || code == ROUTING_PROFILE_UNAVAILABLE
                || code == UNSUPPORTED_CAPABILITY;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }

    private record Work(
            StoredPaymentAttempt attempt, boolean closing, OffsetDateTime payableUntil, boolean restoreLocalH5) {
        @Override
        public String toString() {
            return ToStringAsJson.reflectionToString(this);
        }
    }
}
