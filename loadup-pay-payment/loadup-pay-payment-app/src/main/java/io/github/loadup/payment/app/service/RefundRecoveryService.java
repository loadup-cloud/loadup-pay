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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskLeaseGuard;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.payment.app.model.RecoveryHandlingOutcome;
import io.github.loadup.payment.app.port.OutboundCallDeadline;
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.RefundRecoveryGateway;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.RefundRecoveryCursor;
import io.github.loadup.payment.domain.model.RefundRecoveryKey;
import io.github.loadup.payment.domain.policy.RecoveryPollingPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Continuation generations complement native task claims; neither is channel evidence. */
@Service
public class RefundRecoveryService {
    public static final String TYPE = "pay.payment.refund.progress";
    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);
    private final RefundRecoveryGateway cursors;
    private final TaskTemplate tasks;
    private final ChannelRefundExecutionGateway executions;
    private final RefundExecutionService execution;
    private final PaymentAcceptanceTransactions transactions;
    private final OutboundCallDeadline deadline;
    private final Clock clock;
    private final RecoveryPollingPolicy polling;

    public RefundRecoveryService(
            RefundRecoveryGateway cursors,
            TaskTemplate tasks,
            ChannelRefundExecutionGateway executions,
            RefundExecutionService execution,
            PaymentAcceptanceTransactions transactions,
            OutboundCallDeadline deadline,
            Clock clock,
            RecoveryPollingPolicy polling) {
        this.cursors = cursors;
        this.tasks = tasks;
        this.executions = executions;
        this.execution = execution;
        this.transactions = transactions;
        this.deadline = deadline;
        this.clock = clock;
        this.polling = Objects.requireNonNull(polling);
    }

    /** Registers recovery in the same transaction as the channel execution. */
    public void register(ChannelRefundExecution execution) {
        writable();
        var cursor = RefundRecoveryCursor.init(execution.refund().id(), execution.createdAt());
        cursors.insert(cursor);
        tasks.submit(TaskSubmission.scheduled(
                TYPE, new RefundRecoveryKey(cursor.refundId(), cursor.generation()).bizId(), cursor.dueAt()));
    }

    public RecoveryHandlingOutcome handle(TaskExecution task, TaskLeaseGuard guard) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        var identity = RecoveryTaskProtocol.receive(TYPE, task);
        var key = new RefundRecoveryKey(identity.subjectId(), identity.generation());
        var leaseUntil = requireCurrentClaim(task);
        boolean active = transactions.writeLocal(() -> {
            var current = executions.lock(key.refundId());
            var cursor = cursor(key);
            if (!RecoveryTaskProtocol.current(identity, cursor.position(), task.nextExecuteAt())) {
                return false;
            }
            requireCurrentClaim(task);
            guard.lock();
            if (current.refund().terminal()) {
                cursors.update(cursor, cursor.finish());
                return false;
            }
            return true;
        });
        if (!active) {
            return RecoveryHandlingOutcome.SKIPPED;
        }
        // Existing durable first-submit winner and original-request query logic own all channel side
        // effects.
        deadline.within(leaseBudget(leaseUntil), () -> {
            execution.progress(key.refundId());
            return null;
        });
        return transactions.writeLocal(() -> {
            var current = executions.lock(key.refundId());
            var before = cursor(key);
            if (!RecoveryTaskProtocol.current(identity, before.position(), task.nextExecuteAt())) {
                return RecoveryHandlingOutcome.SKIPPED;
            }
            requireCurrentClaim(task);
            guard.lock();
            if (current.refund().terminal()) {
                cursors.update(before, before.finish());
                return RecoveryHandlingOutcome.COMPLETED;
            } else {
                var nextAt = polling.nextAt(
                        TYPE,
                        key.refundId(),
                        before.generation(),
                        current.createdAt(),
                        before.dueAt(),
                        LocalDateTime.now(clock));
                var next = before.schedule(nextAt, key.generation());
                cursors.update(before, next);
                // Native task claims are not rescheduled while RUNNING; commit a distinct successor
                // atomically.
                tasks.submit(TaskSubmission.scheduled(
                        TYPE, new RefundRecoveryKey(next.refundId(), next.generation()).bizId(), next.dueAt()));
                return RecoveryHandlingOutcome.CONTINUED;
            }
        });
    }

    private LocalDateTime requireCurrentClaim(TaskExecution task) {
        var registered = tasks.find(TYPE, task.bizId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        RecoveryTaskProtocol.requireClaim(TYPE, task, registered, LocalDateTime.now(clock));
        return registered.leaseUntil();
    }

    private Duration leaseBudget(LocalDateTime leaseUntil) {
        var remainingLease = Duration.between(now(), leaseUntil);
        if (remainingLease.compareTo(LEASE_COMMIT_RESERVE) <= 0) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        return remainingLease.minus(LEASE_COMMIT_RESERVE);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }

    private RefundRecoveryCursor cursor(RefundRecoveryKey key) {
        return cursors.lock(key.refundId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
    }

    private void writable() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new CommonException(INVALID_STATE);
        }
    }
}
