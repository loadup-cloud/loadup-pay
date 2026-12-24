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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.converter.PaymentCloseEvidenceConverter;
import io.github.loadup.payment.app.model.PaymentResultApplication;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentAttemptGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.gateway.PaymentCloseEvidenceGateway;
import io.github.loadup.payment.domain.model.PaymentCloseEvidence;
import io.github.loadup.payment.domain.model.StoredPaymentAttempt;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.WechatCodepaySignal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Preserves verified unpaid-close acknowledgements across Y3 rollback without creating a new
 * submission right.
 */
@Service
public class PaymentCloseService {
    static final Duration WECHAT_CODEPAY_WAIT = Duration.ofSeconds(30);
    private final PaymentAcceptanceGateway payments;
    private final PaymentAttemptGateway attempts;
    private final PaymentExecutionLocks locks;
    private final PaymentCloseEvidenceGateway evidence;
    private final PaymentChannelGateway channels;
    private final PaymentResultService results;
    private final PaymentAcceptanceTransactions transactions;
    private final PaymentCloseEvidenceConverter converter;
    private final Clock clock;

    public PaymentCloseService(
            PaymentAcceptanceGateway payments,
            PaymentAttemptGateway attempts,
            PaymentExecutionLocks locks,
            PaymentCloseEvidenceGateway evidence,
            PaymentChannelGateway channels,
            PaymentResultService results,
            PaymentAcceptanceTransactions transactions,
            PaymentCloseEvidenceConverter converter,
            Clock clock) {
        this.payments = payments;
        this.attempts = attempts;
        this.locks = locks;
        this.evidence = evidence;
        this.channels = channels;
        this.results = results;
        this.transactions = transactions;
        this.converter = converter;
        this.clock = clock;
    }

    public PaymentResultApplication close(StoredPaymentAttempt original, OffsetDateTime payableUntil) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        if (original == null || original.attempt().executionEpoch() <= 0) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return transactions.guarded(() -> closeOriginal(original, payableUntil));
    }

    private PaymentResultApplication closeOriginal(StoredPaymentAttempt original, OffsetDateTime payableUntil) {
        var saved = transactions.readSnapshot(() -> {
            var current =
                    attempts.find(original.attempt().id()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            var accepted = payments.find(original.attempt().paymentId())
                    .orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            PaymentExecutionBindings.observable(accepted, current);
            sameAttempt(original, current);
            var known = checked(evidence.find(current.attempt().id()), current);
            if (known.isEmpty() && accepted.payment().state() != PaymentState.CLOSING) {
                throw new CommonException(INVALID_STATE);
            }
            return known;
        });
        if (saved.isPresent()) {
            return results.record(converter.toObservation(saved.get()));
        }

        var target = new ChannelPaymentTarget(
                original.attempt().identity(),
                original.attempt().amount(),
                payableUntil,
                original.attempt().method());
        var observed =
                target.identity().channel() == PaymentBrand.WECHAT && target.method() == PaymentMethod.PAYMENT_CODE
                        ? reverseCodepay(original, target)
                        : channels.close(target, before -> results.rememberAlipayClose(original, payableUntil, before));
        if (observed == null
                || !target.identity().equals(observed.identity())
                || !target.amount().equals(observed.amount())
                || observed.source() != PaymentObservation.Source.QUERY_RESPONSE
                        && observed.source() != PaymentObservation.Source.CLOSE_RESPONSE) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if (observed.kind() != ChannelPaymentOutcome.Kind.NO_COLLECTION) {
            return results.record(observed);
        }
        if (observed.source() != PaymentObservation.Source.CLOSE_RESPONSE) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var recordedAt = LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
        var proof = transactions.writeLocal(() -> {
            // The same parent -> payment gate -> payment -> attempt order as Y3; no remote IO
            // under these locks.
            var locked = locks.lock(original.attempt().paymentId(), original.callerServiceId());
            var current =
                    attempts.lock(original.attempt().id()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            PaymentExecutionBindings.observableContext(locked, current);
            sameAttempt(original, current);
            var prior = checked(evidence.find(current.attempt().id()), current);
            if (prior.isPresent()) {
                return prior.get();
            }
            if (target.identity().channel() == PaymentBrand.WECHAT
                    && target.method() == PaymentMethod.PAYMENT_CODE
                    && results.reversalBlocked(current.attempt().id())) {
                throw new CommonException(INVALID_STATE);
            }
            var value = converter.toEvidence(observed, current.attempt().executionEpoch(), recordedAt);
            evidence.insert(value);
            return value;
        });
        // Failure here leaves the immutable proof committed. A later recovery applies this original
        // observation only.
        return results.record(converter.toObservation(proof));
    }

    private PaymentObservation reverseCodepay(StoredPaymentAttempt original, ChannelPaymentTarget target) {
        String ack = results.reversalAck(original);
        if (ack == null) {
            var started = original.submissionStartedAt().atZone(clock.getZone()).toInstant();
            if (clock.instant().isBefore(started.plus(WECHAT_CODEPAY_WAIT))) {
                var initial = channels.query(target);
                if (initial == null || initial.source() != PaymentObservation.Source.QUERY_RESPONSE) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                return initial;
            }
            var response = channels.close(
                    target,
                    before -> results.checkpointReversal(original, before, WechatCodepaySignal.WECHAT_REVERSE_INTENT));
            if (response == null || response.kind() == ChannelPaymentOutcome.Kind.NO_COLLECTION) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            if (!WechatCodepaySignal.WECHAT_REVERSE_ACK.matches(response)) {
                return response;
            }
            ack = results.checkpointReversal(original, response, WechatCodepaySignal.WECHAT_REVERSE_ACK);
        }
        // Replay the durable ACK after a crash without issuing a second reverse request.
        var after = channels.query(target);
        if (after == null
                || after.source() != PaymentObservation.Source.QUERY_RESPONSE
                || !target.identity().equals(after.identity())
                || !target.amount().equals(after.amount())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if (WechatCodepaySignal.WECHAT_REVERSE_CLOSED_UNPAID.matches(after) && after.channelTransactionNo() == null) {
            var digest = DigestUtils.sha256("wechat-reverse-v1|" + ack + "|" + after.sourceDigest());
            return new PaymentObservation(
                    target.identity(),
                    ChannelPaymentOutcome.Kind.NO_COLLECTION,
                    target.amount(),
                    null,
                    null,
                    PaymentObservation.Source.CLOSE_RESPONSE,
                    "wechat-reverse:" + digest,
                    digest);
        }
        if (after.kind() == ChannelPaymentOutcome.Kind.SUCCEEDED
                || after.kind() == ChannelPaymentOutcome.Kind.CLOSED_WITH_FUNDS_RETURNED
                || WechatCodepaySignal.WECHAT_REVERSE_FUNDS_REVIEW.matches(after)) {
            return after;
        }
        return WechatCodepaySignal.WECHAT_REVERSE_UNRESOLVED.mark(after);
    }

    private Optional<PaymentCloseEvidence> checked(Optional<PaymentCloseEvidence> value, StoredPaymentAttempt current) {
        value.ifPresent(proof -> {
            if (!proof.identity().equals(current.attempt().identity())
                    || !proof.amount().equals(current.attempt().amount())
                    || proof.executionEpoch() != current.attempt().executionEpoch()) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
        });
        return value;
    }

    private void sameAttempt(StoredPaymentAttempt original, StoredPaymentAttempt current) {
        if (!original.attempt().identity().equals(current.attempt().identity())
                || !original.attempt().amount().equals(current.attempt().amount())
                || original.attempt().method() != current.attempt().method()
                || original.attempt().executionEpoch() != current.attempt().executionEpoch()
                || !original.callerServiceId().equals(current.callerServiceId())
                || !original.paymentRequestDigest().equals(current.paymentRequestDigest())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }
}
