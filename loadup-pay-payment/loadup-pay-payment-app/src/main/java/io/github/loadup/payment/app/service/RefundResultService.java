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
import static io.github.loadup.payment.domain.model.RefundReceiptDisposition.APPLIED;
import static io.github.loadup.payment.domain.model.RefundReceiptDisposition.CONFLICT;
import static io.github.loadup.payment.domain.model.RefundReceiptDisposition.IGNORED;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.payment.app.converter.RefundExecutionConverter;
import io.github.loadup.payment.app.model.RefundResultApplication;
import io.github.loadup.payment.app.port.RefundResultCodec;
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.RefundAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.RefundResultGateway;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.RefundReceiptDisposition;
import io.github.loadup.payment.domain.model.RefundResultAnomaly;
import io.github.loadup.payment.domain.model.RefundTransactionClaim;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.RefundObservation;
import io.github.loadup.payment.execution.model.VerifiedChannelRefundNotification;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Internal verified-adapter entry point only. There is no merchant success-injection endpoint. */
@Service
public class RefundResultService {
    private final RefundResultGateway results;
    private final WechatRefundEvidence wechat;
    private final ChannelRefundExecutionGateway executions;
    private final PaymentAcceptanceTransactions transactions;
    private final RefundResultCodec codec;
    private final RefundExecutionConverter converter;
    private final IdGenerator ids;
    private final Clock clock;
    private final RefundExecutionEvents events;
    private final RefundAcceptanceGateway acceptances;

    public RefundResultService(
            RefundResultGateway results,
            ChannelRefundExecutionGateway executions,
            PaymentAcceptanceTransactions transactions,
            RefundResultCodec codec,
            RefundExecutionConverter converter,
            IdGenerator ids,
            Clock clock,
            RefundExecutionEvents events,
            RefundAcceptanceGateway acceptances) {
        this.results = results;
        this.wechat = new WechatRefundEvidence(results, ids);
        this.executions = executions;
        this.transactions = transactions;
        this.codec = codec;
        this.converter = converter;
        this.ids = ids;
        this.clock = clock;
        this.events = events;
        this.acceptances = acceptances;
    }

    boolean requiresQueryOnly(ChannelRefundExecution execution) {
        return execution.prepared().original().channel() == PaymentBrand.WECHAT
                && wechat.hasEvidence(execution.refund().id());
    }

    /** Persist only an authenticated WeChat notice before querying the original refund. */
    public boolean rememberWechatNotice(VerifiedChannelRefundNotification notice) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        if (notice.refund().original().channel() != PaymentBrand.WECHAT
                || !Set.of("SUCCESS", "CLOSED", "ABNORMAL").contains(notice.channelStatus())) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        String payload = codec.encodeNotice(notice);
        return transactions.writeLocal(() -> {
            var execution = executions.lock(notice.refund().refundId());
            if (!execution.prepared().equals(notice.refund()) || execution.submissionStartedAt() == null) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            boolean accepted = wechat.remember(execution, notice, payload, now());
            if (!accepted) {
                hold(execution);
            }
            return accepted;
        });
    }

    public RefundResultApplication record(RefundObservation observation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        if (observation == null) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return transactions.guarded(() -> {
            String digest = codec.factsDigest(observation);
            String payload = codec.encode(observation);
            return transactions.writeLocal(
                    () -> apply(executions.lock(observation.refundId()), observation, digest, payload));
        });
    }

    private RefundResultApplication apply(
            ChannelRefundExecution execution, RefundObservation observation, String digest, String payload) {
        var current = execution.refund();
        var known = results.receipt(current.id(), observation.source(), observation.receiptKey());
        if (known.isPresent()) {
            var receipt = known.get();
            if (!receipt.factsDigest().equals(digest)) {
                return anomaly(execution, receipt.id(), observation, digest, payload, "RECEIPT_FACTS_CONFLICT");
            }
            return present(receipt.disposition(), receipt.id());
        }
        String id = ids.generate();
        String mismatch = mismatch(execution, observation);
        if (mismatch != null) {
            return reject(execution, id, observation, digest, payload, mismatch);
        }
        if (observation.wechatSubmitSuccess() && current.state() == RefundState.FAILED) {
            return reject(execution, id, observation, digest, payload, "TERMINAL_FACT_CONFLICT");
        }
        if (observation.original().channel() == PaymentBrand.WECHAT
                && (!current.terminal()
                        || current.state() == RefundState.FAILED
                                && observation.kind() == ChannelRefundOutcome.Kind.FAILED_WITH_NO_REFUND)) {
            var deferred = wechat.check(observation, payload, now());
            if (deferred.isPresent()) {
                var pending = deferred.get();
                if (pending.disposition() == IGNORED && observation.acceptedAt() != null) {
                    // A verified CLOSED query establishes the bill date independently of settlement.
                    rememberAcceptance(execution, pending.receiptId(), observation, digest, payload, current.version());
                }
                hold(execution);
                return pending;
            }
        }
        if (observation.kind() == ChannelRefundOutcome.Kind.SUCCEEDED) {
            if (current.state() == RefundState.FAILED) {
                return reject(execution, id, observation, digest, payload, "TERMINAL_FACT_CONFLICT");
            }
            var claimed = results.transaction(
                    observation.original().channel(),
                    observation.original().accountScopeHash(),
                    observation.channelRefundTransactionNo());
            var own = results.claim(current.id());
            if (claimed.isPresent() && !matches(claimed.get(), observation)) {
                return reject(execution, id, observation, digest, payload, "REFUND_TRANSACTION_ALREADY_CLAIMED");
            }
            if (own.isPresent() && !matches(own.get(), observation)) {
                return reject(execution, id, observation, digest, payload, "REFUND_TRANSACTION_CONFLICT");
            }
            if (current.state() == RefundState.SUCCEEDED) {
                if (own.isEmpty()
                        || claimed.isEmpty()
                        || !own.get().id().equals(claimed.get().id())
                        || !Objects.equals(
                                current.terminalEvidenceId(), own.get().receiptId())
                        || !observation.channelRefundTransactionNo().equals(execution.channelRefundTransactionNo())
                        || !observation.succeededAt().equals(execution.succeededAt())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                return receipt(execution, id, observation, digest, payload, IGNORED, null);
            }
            if (own.isPresent() || claimed.isPresent()) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            results.insertClaim(converter.toClaim(ids.generate(), observation, id));
        } else if (observation.kind() == ChannelRefundOutcome.Kind.FAILED_WITH_NO_REFUND
                && current.state() == RefundState.SUCCEEDED) {
            return reject(execution, id, observation, digest, payload, "TERMINAL_FACT_CONFLICT");
        }
        if (current.terminal()) {
            return receipt(execution, id, observation, digest, payload, IGNORED, null);
        }
        var next = current.recordOutcome(converter.toOutcome(observation, id));
        if (next.equals(current)) {
            return receipt(execution, id, observation, digest, payload, IGNORED, null);
        }
        var succeededAt = next.state() == RefundState.SUCCEEDED ? observation.succeededAt() : null;
        var transaction = succeededAt == null ? null : observation.channelRefundTransactionNo();
        executions.update(execution, next, execution.submissionStartedAt(), transaction, succeededAt);
        events.publish(execution.snapshot(next, succeededAt));
        return receipt(execution, id, observation, digest, payload, APPLIED, null, next.version());
    }

    /**
     * A local ambiguous transport failure is not a verified channel result or a financial receipt.
     */
    public void uncertain(String refundId) {
        transactions.writeLocal(() -> {
            hold(executions.lock(refundId));
            return true;
        });
    }

    private void hold(ChannelRefundExecution execution) {
        var current = execution.refund();
        if (!current.terminal() && current.state() != RefundState.UNKNOWN) {
            if (execution.submissionStartedAt() == null) {
                throw new CommonException(INVALID_STATE);
            }
            var next = current.recordOutcome(
                    new ChannelRefundOutcome(current.id(), ChannelRefundOutcome.Kind.UNKNOWN, current.amount(), null));
            executions.update(execution, next, execution.submissionStartedAt(), null, null);
            events.publish(execution.snapshot(next, null));
        }
    }

    private String mismatch(ChannelRefundExecution execution, RefundObservation observation) {
        var prepared = execution.prepared();
        if (!prepared.original().equals(observation.original())
                || !prepared.originalChannelTransactionNo().equals(observation.originalChannelTransactionNo())
                || !prepared.channelRefundNo().equals(observation.channelRefundNo())) {
            return "REFUND_IDENTITY_MISMATCH";
        }
        if (!prepared.amount().equals(observation.amount())) {
            return "REFUND_AMOUNT_MISMATCH";
        }
        if (execution.submissionStartedAt() == null) {
            return "OBSERVATION_BEFORE_SUBMISSION";
        }
        if (observation.acceptedAt() != null && observation.acceptedAt().isBefore(execution.originalSucceededAt())) {
            return "REFUND_ACCEPTANCE_TIME_MISMATCH";
        }
        if (observation.succeededAt() != null && observation.succeededAt().isBefore(execution.originalSucceededAt())) {
            return "REFUND_SUCCESS_TIME_MISMATCH";
        }
        return null;
    }

    private boolean matches(RefundTransactionClaim claim, RefundObservation o) {
        return claim.refundId().equals(o.refundId())
                && claim.original().equals(o.original())
                && claim.originalChannelTransactionNo().equals(o.originalChannelTransactionNo())
                && claim.channelRefundNo().equals(o.channelRefundNo())
                && claim.amount().equals(o.amount())
                && claim.channelRefundTransactionNo().equals(o.channelRefundTransactionNo())
                && claim.succeededAt().equals(o.succeededAt());
    }

    private RefundResultApplication reject(
            ChannelRefundExecution execution,
            String id,
            RefundObservation o,
            String digest,
            String payload,
            String reason) {
        receipt(execution, id, o, digest, payload, CONFLICT, reason);
        return anomaly(execution, id, o, digest, payload, reason);
    }

    private RefundResultApplication anomaly(
            ChannelRefundExecution execution,
            String id,
            RefundObservation o,
            String digest,
            String payload,
            String reason) {
        results.recordAnomaly(
                new RefundResultAnomaly(ids.generate(), o.refundId(), id, reason, digest, payload, now()));
        return present(CONFLICT, id);
    }

    private RefundResultApplication receipt(
            ChannelRefundExecution execution,
            String id,
            RefundObservation observation,
            String digest,
            String payload,
            RefundReceiptDisposition disposition,
            String reason) {
        return receipt(
                execution,
                id,
                observation,
                digest,
                payload,
                disposition,
                reason,
                execution.refund().version());
    }

    private RefundResultApplication receipt(
            ChannelRefundExecution execution,
            String id,
            RefundObservation observation,
            String digest,
            String payload,
            RefundReceiptDisposition disposition,
            String reason,
            long version) {
        results.insertReceipt(converter.toReceipt(id, observation, digest, payload, disposition, reason, now()));
        if (disposition != CONFLICT && observation.acceptedAt() != null) {
            rememberAcceptance(execution, id, observation, digest, payload, version);
        }
        return present(disposition, id);
    }

    private void rememberAcceptance(
            ChannelRefundExecution execution,
            String id,
            RefundObservation observation,
            String digest,
            String payload,
            long version) {
        if (!acceptances.remember(converter.toAcceptance(observation, id), version)) {
            results.recordAnomaly(new RefundResultAnomaly(
                    ids.generate(),
                    execution.refund().id(),
                    id,
                    "REFUND_ACCEPTANCE_TIME_CONFLICT",
                    digest,
                    payload,
                    now()));
        }
    }

    private RefundResultApplication present(RefundReceiptDisposition disposition, String id) {
        return new RefundResultApplication(disposition, id);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
