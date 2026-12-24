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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.NOT_FOUND;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.OUTCOME_UNKNOWN;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.payment.domain.model.PaymentReceiptDisposition.APPLIED;
import static io.github.loadup.payment.domain.model.PaymentReceiptDisposition.CONFLICT;
import static io.github.loadup.payment.domain.model.PaymentReceiptDisposition.IGNORED;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.converter.PaymentAcceptanceConverter;
import io.github.loadup.payment.app.converter.PaymentControlConverter;
import io.github.loadup.payment.app.converter.PaymentResultConverter;
import io.github.loadup.payment.app.model.LockedPayment;
import io.github.loadup.payment.app.model.PaymentResultApplication;
import io.github.loadup.payment.app.port.PaymentResultCodec;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentAttemptGateway;
import io.github.loadup.payment.domain.gateway.PaymentControlGateway;
import io.github.loadup.payment.domain.gateway.PaymentResultGateway;
import io.github.loadup.payment.domain.model.ChannelTransactionClaim;
import io.github.loadup.payment.domain.model.GateState;
import io.github.loadup.payment.domain.model.NoCollectionEvidence;
import io.github.loadup.payment.domain.model.PaymentAttemptState;
import io.github.loadup.payment.domain.model.PaymentReceiptDisposition;
import io.github.loadup.payment.domain.model.PaymentResultAnomaly;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.domain.model.StoredPaymentAttempt;
import io.github.loadup.payment.execution.model.AlipayCloseReview;
import io.github.loadup.payment.execution.model.AlipayH5ChannelAction;
import io.github.loadup.payment.execution.model.ChannelPaymentExecution;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.PreparedChannelPayment;
import io.github.loadup.payment.execution.model.WechatCodepaySignal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Y3 internal use case. Call only with authenticated, account-verified adapter facts. No
 * merchant/operations HTTP endpoint accepts an observation or an evidence id.
 */
@Component
public class PaymentResultService {
    private final PaymentAcceptanceGateway payments;
    private final PaymentControlGateway changes;
    private final PaymentAttemptGateway attempts;
    private final PaymentResultGateway results;
    private final PaymentExecutionLocks locks;
    private final PaymentAcceptanceTransactions transactions;
    private final PaymentResultCodec codec;
    private final PaymentResultConverter converter;
    private final PaymentControlConverter updates;
    private final PaymentAcceptanceConverter views;
    private final PaymentEvents events;
    private final IdGenerator ids;
    private final Clock clock;
    private final PaymentActionService actions;

    public PaymentResultService(
            PaymentAcceptanceGateway payments,
            PaymentControlGateway changes,
            PaymentAttemptGateway attempts,
            PaymentResultGateway results,
            PaymentExecutionLocks locks,
            PaymentAcceptanceTransactions transactions,
            PaymentResultCodec codec,
            PaymentResultConverter converter,
            PaymentControlConverter updates,
            PaymentAcceptanceConverter views,
            PaymentEvents events,
            IdGenerator ids,
            Clock clock,
            PaymentActionService actions) {
        this.payments = payments;
        this.changes = changes;
        this.attempts = attempts;
        this.results = results;
        this.locks = locks;
        this.transactions = transactions;
        this.codec = codec;
        this.converter = converter;
        this.updates = updates;
        this.views = views;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
        this.actions = actions;
    }

    public PaymentResultApplication record(PaymentObservation observation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        if (observation == null) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return transactions.guarded(() -> {
            String digest = codec.factsDigest(observation);
            String payload = codec.encode(observation);
            var original =
                    payments.find(observation.identity().paymentId()).orElseThrow(() -> new CommonException(NOT_FOUND));
            return transactions.writeLocal(() -> apply(original.callerServiceId(), observation, digest, payload));
        });
    }

    /** Checkpoint the first verified unpaid trade before Alipay close IO, without advancing money or attempt state. */
    void rememberAlipayClose(StoredPaymentAttempt original, OffsetDateTime deadline, PaymentObservation before) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        var attempt = original.attempt();
        if (before == null
                || deadline == null
                || attempt.identity().channel() != PaymentBrand.ALIPAY
                || !attempt.identity().equals(before.identity())
                || !attempt.amount().equals(before.amount())
                || before.source() != PaymentObservation.Source.QUERY_RESPONSE
                || before.kind() != ChannelPaymentOutcome.Kind.ACCEPTED
                || before.channelTransactionNo() == null) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        String key = "alipay-close-intent:" + attempt.executionEpoch() + ":"
                + attempt.method().name() + ":" + deadline.toInstant();
        var intent = new PaymentObservation(
                before.identity(),
                before.kind(),
                before.amount(),
                before.channelTransactionNo(),
                null,
                before.source(),
                key,
                before.sourceDigest());
        var digest = codec.factsDigest(intent);
        var payload = codec.encode(intent);
        var saved = transactions.writeLocal(() -> {
            var accepted = lockClosingAttempt(original).payment();
            var prior = results.receipt(attempt.id(), intent.source(), key);
            if (prior.isPresent()) {
                var receipt = prior.get();
                if (!receipt.factsDigest().equals(digest)) {
                    anomaly(accepted, receipt.id(), intent, digest, payload, "ALIPAY_CLOSE_TRADE_CONFLICT");
                    return false;
                }
                return true;
            }
            receipt(accepted, ids.generate(), intent, digest, payload, IGNORED, "ALIPAY_CLOSE_INTENT");
            return true;
        });
        if (!saved) {
            throw new CommonException(OUTCOME_UNKNOWN);
        }
    }

    private LockedPayment lockClosingAttempt(StoredPaymentAttempt original) {
        var attempt = original.attempt();
        var locked = locks.lock(attempt.paymentId(), original.callerServiceId());
        var current = attempts.lock(attempt.id()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        PaymentExecutionBindings.activeContext(locked, current);
        if (!current.attempt().identity().equals(attempt.identity())
                || !current.attempt().amount().equals(attempt.amount())
                || current.attempt().method() != attempt.method()
                || current.attempt().executionEpoch() != attempt.executionEpoch()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if (locked.payment().payment().state() != PaymentState.CLOSING
                || locked.gate().gate().state() != GateState.FENCED) {
            throw new CommonException(INVALID_STATE);
        }
        return locked;
    }

    String reversalAck(StoredPaymentAttempt original) {
        return transactions
                .readSnapshot(() -> results.receipt(
                        original.attempt().id(),
                        PaymentObservation.Source.CLOSE_RESPONSE,
                        WechatCodepaySignal.WECHAT_REVERSE_ACK.name()))
                .map(receipt -> {
                    if (!original.attempt().identity().equals(receipt.identity())) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    return receipt.sourceDigest();
                })
                .orElse(null);
    }

    /** The same payment lock serializes channel reversal with callbacks and late submit results. */
    String checkpointReversal(StoredPaymentAttempt original, PaymentObservation value, WechatCodepaySignal signal) {
        var attempt = original.attempt();
        boolean ack = signal == WechatCodepaySignal.WECHAT_REVERSE_ACK;
        if ((!ack && signal != WechatCodepaySignal.WECHAT_REVERSE_INTENT)
                || !signal.matches(value)
                || !attempt.identity().equals(value.identity())
                || !attempt.amount().equals(value.amount())
                || attempt.identity().channel() != PaymentBrand.WECHAT
                || attempt.method() != PaymentMethod.PAYMENT_CODE
                || value.source()
                        != (ack
                                ? PaymentObservation.Source.CLOSE_RESPONSE
                                : PaymentObservation.Source.QUERY_RESPONSE)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return transactions.writeLocal(() -> {
            var locked = lockClosingAttempt(original);
            if (ack
                    ? !reversing(attempt.id())
                    : reversalBlocked(attempt.id())
                            || paidSignalRecorded(attempt.id())
                            || results.receipt(
                                            attempt.id(),
                                            PaymentObservation.Source.CLOSE_RESPONSE,
                                            WechatCodepaySignal.WECHAT_REVERSE_ACK.name())
                                    .isPresent()) {
                throw new CommonException(INVALID_STATE);
            }
            var prior = results.receipt(attempt.id(), value.source(), value.receiptKey());
            if (ack && prior.isPresent()) {
                return prior.get().sourceDigest();
            }
            var checkpoint =
                    prior.isEmpty() ? value : retryIntent(value, prior.get().receivedAt());
            receipt(
                    locked.payment(),
                    ids.generate(),
                    checkpoint,
                    codec.factsDigest(checkpoint),
                    codec.encode(checkpoint),
                    IGNORED,
                    signal.name());
            return value.sourceDigest();
        });
    }

    // Serialize dispatch under the attempt lock. Check the preceding slot too so a time
    // boundary cannot authorize another send while the first HTTP request is in flight.
    private PaymentObservation retryIntent(PaymentObservation value, LocalDateTime first) {
        var now = now();
        var wait = PaymentCloseService.WECHAT_CODEPAY_WAIT;
        long slot = Duration.between(first, now).dividedBy(wait);
        var id = value.identity().attemptId();
        String prefix = value.receiptKey() + ":";
        if (slot < 1
                || results.receipt(id, value.source(), prefix + slot).isPresent()
                || results.receipt(id, value.source(), prefix + (slot - 1))
                        .filter(last -> now.isBefore(last.receivedAt().plus(wait)))
                        .isPresent()) {
            throw new CommonException(OUTCOME_UNKNOWN);
        }
        return new PaymentObservation(
                value.identity(),
                value.kind(),
                value.amount(),
                value.channelTransactionNo(),
                null,
                value.source(),
                prefix + slot,
                value.sourceDigest());
    }

    private boolean paidSignalRecorded(String id) {
        return results.receipt(
                                id,
                                PaymentObservation.Source.CALLBACK,
                                WechatCodepaySignal.WECHAT_CODEPAY_SUCCESS_NOTICE.name())
                        .isPresent()
                || results.receipt(
                                id,
                                PaymentObservation.Source.SUBMIT_RESPONSE,
                                WechatCodepaySignal.WECHAT_CODEPAY_SUCCESS_NOTICE.name())
                        .isPresent()
                || results.receipt(
                                id,
                                PaymentObservation.Source.SUBMIT_RESPONSE,
                                WechatCodepaySignal.WECHAT_CODEPAY_ALREADY_PAID.name())
                        .isPresent();
    }

    private boolean differentPaidTransaction(PaymentObservation observation) {
        if (observation.channelTransactionNo() == null) {
            return false;
        }
        for (var source : new PaymentObservation.Source[] {
            PaymentObservation.Source.CALLBACK, PaymentObservation.Source.SUBMIT_RESPONSE
        }) {
            var saved = results.receipt(
                    observation.identity().attemptId(),
                    source,
                    WechatCodepaySignal.WECHAT_CODEPAY_SUCCESS_NOTICE.name());
            if (saved.isPresent()
                    && !saved.get()
                            .factsDigest()
                            .equals(codec.factsDigest(WechatCodepaySignal.paidSignal(
                                    observation.identity(),
                                    observation.amount(),
                                    observation.channelTransactionNo(),
                                    source,
                                    observation.sourceDigest())))) {
                return true;
            }
        }
        return false;
    }

    private void blockCodepay(StoredPaymentAcceptance accepted, PaymentObservation observation) {
        String id = observation.identity().attemptId();
        if (!reversalBlocked(id)) {
            var block = new PaymentObservation(
                    observation.identity(),
                    ChannelPaymentOutcome.Kind.UNKNOWN,
                    observation.amount(),
                    observation.channelTransactionNo(),
                    null,
                    PaymentObservation.Source.CLOSE_RESPONSE,
                    WechatCodepaySignal.WECHAT_REVERSE_BLOCKED.name(),
                    observation.sourceDigest());
            receipt(
                    accepted,
                    ids.generate(),
                    block,
                    codec.factsDigest(block),
                    codec.encode(block),
                    CONFLICT,
                    "WECHAT_REVERSE_FUNDS_REVIEW");
        }
    }

    private boolean canReleaseCodepay(String id, PaymentObservation observation) {
        if (reversalBlocked(id) || paidSignalRecorded(id)) {
            return false;
        }
        if (observation.source() == PaymentObservation.Source.SUBMIT_RESPONSE) {
            return WechatCodepaySignal.rejectedSubmission(observation) && !reversing(id);
        }
        return observation.source() == PaymentObservation.Source.CLOSE_RESPONSE
                && observation.receiptKey().equals("wechat-reverse:" + observation.sourceDigest())
                && reversing(id)
                && results.receipt(
                                id,
                                PaymentObservation.Source.CLOSE_RESPONSE,
                                WechatCodepaySignal.WECHAT_REVERSE_ACK.name())
                        .isPresent();
    }

    private boolean reversing(String id) {
        return results.receipt(
                        id, PaymentObservation.Source.QUERY_RESPONSE, WechatCodepaySignal.WECHAT_REVERSE_INTENT.name())
                .isPresent();
    }

    boolean reversalBlocked(String id) {
        return results.receipt(
                        id, PaymentObservation.Source.CLOSE_RESPONSE, WechatCodepaySignal.WECHAT_REVERSE_BLOCKED.name())
                .isPresent();
    }

    public PaymentResultApplication recordSubmission(
            PreparedChannelPayment original, ChannelPaymentSubmission submission) {
        return recordWithAction(original, submission);
    }

    public PaymentResultApplication recordRecovery(
            ChannelPaymentRecovery original, ChannelPaymentSubmission submission) {
        if (submission == null
                || submission.observation() == null
                || submission.observation().source() != PaymentObservation.Source.QUERY_RESPONSE) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return recordWithAction(original, submission);
    }

    private PaymentResultApplication recordWithAction(
            ChannelPaymentExecution original, ChannelPaymentSubmission submission) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        if (original == null
                || submission == null
                || !original.identity().equals(submission.identity())
                || !original.amount().equals(submission.amount())) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        if (submission.observation() == null) {
            if (!(original instanceof PreparedChannelPayment)
                    || !(submission.action() instanceof AlipayH5ChannelAction)) {
                throw new CommonException(INVALID_ARGUMENT);
            }
            return transactions.guarded(() -> {
                var accepted = payments.find(original.identity().paymentId())
                        .orElseThrow(() -> new CommonException(NOT_FOUND));
                return transactions.writeLocal(() -> {
                    var current = locks.lock(original.identity().paymentId(), accepted.callerServiceId());
                    actions.record(current, original, submission, null);
                    // No observation, receipt, state transition, successful capacity or result event
                    // exists yet.
                    return new PaymentResultApplication(IGNORED, null, actions.present(current));
                });
            });
        }
        if (submission.action() == null) {
            return record(submission.observation());
        }
        return transactions.guarded(() -> {
            var observation = submission.observation();
            String digest = codec.factsDigest(observation);
            String payload = codec.encode(observation);
            var accepted =
                    payments.find(original.identity().paymentId()).orElseThrow(() -> new CommonException(NOT_FOUND));
            return transactions.writeLocal(() -> {
                var applied = apply(accepted.callerServiceId(), observation, digest, payload);
                if (applied.disposition() == CONFLICT) {
                    return applied;
                }
                // Re-read under the same parent/payment locks; Y3 may already have observed a
                // terminal winner.
                var current = locks.lock(original.identity().paymentId(), accepted.callerServiceId());
                actions.record(current, original, submission, applied.receiptId());
                return new PaymentResultApplication(
                        applied.disposition(), applied.receiptId(), actions.present(current));
            });
        });
    }

    private PaymentResultApplication apply(
            String caller, PaymentObservation observation, String digest, String payload) {
        var locked = locks.lock(observation.identity().paymentId(), caller);
        var accepted = locked.payment();
        var prior = results.receipt(observation.identity().attemptId(), observation.source(), observation.receiptKey());
        if (prior.isPresent()) {
            var receipt = prior.get();
            if (!receipt.factsDigest().equals(digest)) {
                if (WechatCodepaySignal.paidSignal(observation)
                        && receipt.identity().equals(observation.identity())) {
                    blockCodepay(accepted, observation);
                }
                return anomaly(accepted, receipt.id(), observation, digest, payload, "RECEIPT_FACTS_CONFLICT");
            }
            return present(receipt.disposition(), receipt.id(), accepted);
        }
        String receiptId = ids.generate();
        var attempt =
                attempts.lock(observation.identity().attemptId()).orElseThrow(() -> new CommonException(NOT_FOUND));
        var rejection = PaymentExecutionBindings.observationRejection(
                accepted, attempt, observation.identity(), observation.amount());
        if (rejection != null) {
            return reject(accepted, receiptId, observation, digest, payload, rejection.name());
        }
        PaymentExecutionBindings.observableContext(locked, attempt);
        if (observation.identity().channel() == PaymentBrand.WECHAT
                && attempt.attempt().method() == PaymentMethod.PAYMENT_CODE) {
            var kind = observation.kind();
            var id = attempt.attempt().id();
            boolean returned = kind == ChannelPaymentOutcome.Kind.CLOSED_WITH_FUNDS_RETURNED
                    || WechatCodepaySignal.WECHAT_REVERSE_FUNDS_REVIEW.matches(observation);
            boolean paidSignal = WechatCodepaySignal.paidSignal(observation);
            boolean paid = paidSignal || kind == ChannelPaymentOutcome.Kind.SUCCEEDED;
            boolean mismatch = paid && differentPaidTransaction(observation);
            if (returned || mismatch || paid && (reversing(id) || reversalBlocked(id))) {
                blockCodepay(accepted, observation);
                return reject(
                        accepted,
                        receiptId,
                        observation,
                        digest,
                        payload,
                        mismatch
                                ? "WECHAT_CODEPAY_TRANSACTION_CONFLICT"
                                : kind == ChannelPaymentOutcome.Kind.CLOSED_WITH_FUNDS_RETURNED
                                        ? "WECHAT_REVOKED_REQUIRES_COMPENSATION"
                                        : returned ? "WECHAT_REVERSE_FUNDS_REVIEW" : "WECHAT_SUCCESS_DURING_REVERSAL");
            }
            if (paidSignal) {
                if (attempt.attempt().canSafelyReplace()) {
                    return reject(accepted, receiptId, observation, digest, payload, "TERMINAL_FACT_CONFLICT");
                }
                return receipt(accepted, receiptId, observation, digest, payload, IGNORED, observation.receiptKey());
            }
            if (WechatCodepaySignal.WECHAT_REVERSE_UNRESOLVED.matches(observation)
                    || kind == ChannelPaymentOutcome.Kind.NO_COLLECTION && !canReleaseCodepay(id, observation)) {
                return reject(accepted, receiptId, observation, digest, payload, "WECHAT_REVERSE_UNRESOLVED");
            }
        }
        var review = AlipayCloseReview.from(observation);
        if (review.isPresent()) {
            return reject(
                    accepted,
                    receiptId,
                    observation,
                    digest,
                    payload,
                    review.get().name());
        }
        if (observation.kind() == ChannelPaymentOutcome.Kind.CLOSED_WITH_FUNDS_RETURNED) {
            return reject(accepted, receiptId, observation, digest, payload, "FUNDS_RETURNED_REQUIRES_COMPENSATION");
        }
        if (observation.kind() == ChannelPaymentOutcome.Kind.SUCCEEDED) {
            return success(locked, attempt, receiptId, observation, digest, payload);
        }
        if (observation.kind() == ChannelPaymentOutcome.Kind.NO_COLLECTION) {
            return noCollection(locked, attempt, receiptId, observation, digest, payload);
        }
        // Intermediate observations cannot undo either a positive or a negative terminal fact.
        if (terminal(accepted.payment().state())
                || attempt.attempt().canSafelyReplace()
                || attempt.attempt().state() == PaymentAttemptState.SUCCEEDED) {
            return receipt(accepted, receiptId, observation, digest, payload, IGNORED, null);
        }
        var updated = attempt.applyOutcome(outcome(observation, receiptId), false);
        var order = accepted.payment().applyAttempt(updated.attempt());
        if (!updated.equals(attempt)) {
            attempts.update(updated, attempt.rowVersion());
        }
        var changed = updates.withPayment(accepted, order, accepted.terminalEvidenceId());
        if (order.version() != accepted.payment().version()) {
            changes.updatePayment(changed, accepted.payment().version());
            events.publishSnapshot(changed, now());
        }
        return receipt(
                changed, receiptId, observation, digest, payload, updated.equals(attempt) ? IGNORED : APPLIED, null);
    }

    private PaymentResultApplication success(
            LockedPayment locked,
            StoredPaymentAttempt attempt,
            String id,
            PaymentObservation observation,
            String digest,
            String payload) {
        var accepted = locked.payment();
        if (accepted.payment().state() == PaymentState.FAILED
                || accepted.payment().state() == PaymentState.CLOSED
                || attempt.attempt().canSafelyReplace()) {
            return reject(accepted, id, observation, digest, payload, "TERMINAL_FACT_CONFLICT");
        }
        var claimed = results.transaction(
                observation.identity().channel(),
                observation.identity().accountScopeHash(),
                observation.channelTransactionNo());
        if (claimed.isPresent() && !matches(claimed.get(), observation)) {
            return reject(accepted, id, observation, digest, payload, "CHANNEL_TRANSACTION_ALREADY_CLAIMED");
        }
        var own = results.attemptClaim(observation.identity().attemptId());
        if (own.isPresent() && !matches(own.get(), observation)) {
            return reject(accepted, id, observation, digest, payload, "ATTEMPT_TRANSACTION_CONFLICT");
        }
        if (accepted.payment().state() == PaymentState.SUCCEEDED) {
            if (attempt.attempt().state() != PaymentAttemptState.SUCCEEDED
                    || own.isEmpty()
                    || claimed.isEmpty()
                    || !own.get().id().equals(claimed.get().id())
                    || !Objects.equals(accepted.terminalEvidenceId(), own.get().receiptId())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return receipt(accepted, id, observation, digest, payload, IGNORED, null);
        }
        if (claimed.isPresent() || own.isPresent()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var updated = attempt.applyOutcome(outcome(observation, id), false);
        var succeeded = updates.withPayment(accepted, accepted.payment().applyAttempt(updated.attempt()), id);
        results.insertClaim(converter.toClaim(ids.generate(), observation, id));
        attempts.update(updated, attempt.rowVersion());
        results.completeSuccess(succeeded, accepted.payment().version(), observation.succeededAt());
        var applied = receipt(succeeded, id, observation, digest, payload, APPLIED, null);
        events.publish(succeeded, locked.gate().gate().state() == GateState.FENCED, now());
        return applied;
    }

    private PaymentResultApplication noCollection(
            LockedPayment locked,
            StoredPaymentAttempt attempt,
            String id,
            PaymentObservation observation,
            String digest,
            String payload) {
        var accepted = locked.payment();
        if (accepted.payment().state() == PaymentState.SUCCEEDED
                || attempt.attempt().state() == PaymentAttemptState.SUCCEEDED) {
            return reject(accepted, id, observation, digest, payload, "TERMINAL_FACT_CONFLICT");
        }
        if (attempt.attempt().canSafelyReplace() && terminal(accepted.payment().state())) {
            return receipt(accepted, id, observation, digest, payload, IGNORED, null);
        }
        if (attempt.attempt().attemptNo() != 1) {
            return reject(accepted, id, observation, digest, payload, "PAYMENT_WIDE_PROOF_REQUIRED");
        }
        if (terminal(accepted.payment().state())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var gate = locked.gate();
        if (gate.gate().state() != GateState.FENCED) {
            changes.updateGate(
                    updates.withGate(
                            gate, gate.gate().fence(Math.max(1, gate.gate().fenceEpoch()))),
                    gate.rowVersion());
        }
        var updated = attempt.applyOutcome(outcome(observation, id), true);
        var proof = new NoCollectionEvidence(id, accepted.payment().id(), true);
        var order = accepted.payment().state() == PaymentState.CLOSING
                ? accepted.payment().close(proof)
                : accepted.payment().fail(proof);
        var failed = updates.withPayment(accepted, order, id);
        if (!updated.equals(attempt)) {
            attempts.update(updated, attempt.rowVersion());
        }
        changes.updatePayment(failed, accepted.payment().version());
        var applied = receipt(failed, id, observation, digest, payload, APPLIED, null);
        events.publish(failed, true, now());
        return applied;
    }

    private boolean matches(ChannelTransactionClaim claim, PaymentObservation observation) {
        return claim.identity().equals(observation.identity())
                && claim.amount().equals(observation.amount())
                && claim.channelTransactionNo().equals(observation.channelTransactionNo())
                && claim.succeededAt().equals(observation.succeededAt());
    }

    private ChannelPaymentOutcome outcome(PaymentObservation observation, String evidenceId) {
        return new ChannelPaymentOutcome(observation.kind(), observation.identity(), observation.amount(), evidenceId);
    }

    private PaymentResultApplication reject(
            StoredPaymentAcceptance accepted,
            String id,
            PaymentObservation observation,
            String digest,
            String payload,
            String reason) {
        receipt(accepted, id, observation, digest, payload, CONFLICT, reason);
        return anomaly(accepted, id, observation, digest, payload, reason);
    }

    private PaymentResultApplication anomaly(
            StoredPaymentAcceptance accepted,
            String receiptId,
            PaymentObservation observation,
            String digest,
            String payload,
            String reason) {
        results.recordAnomaly(new PaymentResultAnomaly(
                ids.generate(),
                accepted.payment().id(),
                observation.identity().attemptId(),
                receiptId,
                reason,
                digest,
                payload,
                now()));
        return present(CONFLICT, receiptId, accepted);
    }

    private PaymentResultApplication receipt(
            StoredPaymentAcceptance accepted,
            String id,
            PaymentObservation observation,
            String digest,
            String payload,
            PaymentReceiptDisposition disposition,
            String reason) {
        results.insertReceipt(converter.toReceipt(id, observation, digest, payload, disposition, reason, now()));
        return present(disposition, id, accepted);
    }

    private PaymentResultApplication present(
            PaymentReceiptDisposition disposition, String receiptId, StoredPaymentAcceptance accepted) {
        return new PaymentResultApplication(disposition, receiptId, views.toDTO(accepted));
    }

    private boolean terminal(PaymentState state) {
        return state == PaymentState.SUCCEEDED || state == PaymentState.FAILED || state == PaymentState.CLOSED;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }
}
