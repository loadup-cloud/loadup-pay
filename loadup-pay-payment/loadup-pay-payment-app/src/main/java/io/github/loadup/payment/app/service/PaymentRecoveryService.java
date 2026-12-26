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
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.model.RecoveryHandlingOutcome;
import io.github.loadup.payment.app.port.OutboundCallDeadline;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentRecoveryGateway;
import io.github.loadup.payment.domain.model.PaymentRecoveryCursor;
import io.github.loadup.payment.domain.model.PaymentRecoveryKey;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.domain.policy.RecoveryPollingPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Continuation generations complement native task claims; neither is channel evidence. */
@Service
public class PaymentRecoveryService {
    public static final String TYPE = "pay.payment.collection.progress";
    public static final String INITIAL_TYPE = "pay.payment.collection.initial";
    private boolean separateInitial;

    @Value("${loadup.modules.payment.separate-initial:false}")
    void separateInitial(boolean enabled) {
        this.separateInitial = enabled;
    }

    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);
    private final PaymentRecoveryGateway cursors;
    private final TaskTemplate tasks;
    private final PaymentExecutionLocks locks;
    private final PaymentAcceptanceGateway payments;
    private final PaymentExecutionService execution;
    private final PaymentAcceptanceTransactions transactions;
    private final OutboundCallDeadline deadline;
    private final Clock clock;
    private final RecoveryPollingPolicy polling;

    public PaymentRecoveryService(
            PaymentRecoveryGateway cursors,
            TaskTemplate tasks,
            PaymentExecutionLocks locks,
            PaymentExecutionService execution,
            PaymentAcceptanceGateway payments,
            PaymentAcceptanceTransactions transactions,
            OutboundCallDeadline deadline,
            Clock clock,
            RecoveryPollingPolicy polling) {
        this.cursors = cursors;
        this.tasks = tasks;
        this.locks = locks;
        this.execution = execution;
        this.payments = payments;
        this.transactions = transactions;
        this.deadline = deadline;
        this.clock = clock;
        this.polling = Objects.requireNonNull(polling);
    }

    /** The original acceptance and its first wake-up commit atomically. */
    public void register(StoredPaymentAcceptance stored) {
        writable();
        if (stored.payment().state() != PaymentState.INIT
                || stored.payment().version() != 0
                || stored.payment().activeAttemptId() != null) {
            throw new CommonException(INVALID_STATE);
        }
        var cursor = PaymentRecoveryCursor.init(
                stored.payment().id(), stored.payment().initiatedAt());
        cursors.insert(cursor);
        tasks.submit(TaskSubmission.scheduled(
                separateInitial ? INITIAL_TYPE : TYPE,
                new PaymentRecoveryKey(cursor.paymentId(), cursor.generation()).bizId(),
                cursor.dueAt()));
    }

    public RecoveryHandlingOutcome handle(TaskExecution task, TaskLeaseGuard guard) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        boolean initial = task != null && INITIAL_TYPE.equals(task.taskType());
        var identity = RecoveryTaskProtocol.receive(initial ? INITIAL_TYPE : TYPE, task);
        if (initial && identity.generation() != 0) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var key = new PaymentRecoveryKey(identity.subjectId(), identity.generation());
        var leaseUntil = requireCurrentClaim(task);
        boolean active = transactions.writeLocal(() -> {
            var request = lockPayment(key.paymentId());
            var cursor = cursor(key);
            if (!RecoveryTaskProtocol.current(identity, cursor.position(), task.nextExecuteAt())) {
                return false;
            }
            requireCurrentClaim(task);
            guard.lock();
            if (terminal(request)) {
                cursors.update(cursor, cursor.finish());
                return false;
            }
            return true;
        });
        if (!active) {
            return RecoveryHandlingOutcome.SKIPPED;
        }
        // The durable Y2 winner owns first submit; recovery of a started attempt only queries or closes
        // its original
        // request.
        deadline.within(leaseBudget(leaseUntil), () -> {
            execution.progress(key.paymentId());
            return null;
        });
        return transactions.writeLocal(() -> {
            var request = lockPayment(key.paymentId());
            var before = cursor(key);
            if (!RecoveryTaskProtocol.current(identity, before.position(), task.nextExecuteAt())) {
                return RecoveryHandlingOutcome.SKIPPED;
            }
            requireCurrentClaim(task);
            guard.lock();
            if (terminal(request)) {
                cursors.update(before, before.finish());
                return RecoveryHandlingOutcome.COMPLETED;
            } else {
                var nextAt = polling.nextAt(
                        TYPE,
                        key.paymentId(),
                        before.generation(),
                        request.payment().initiatedAt(),
                        before.dueAt(),
                        LocalDateTime.now(clock));
                var next = before.schedule(nextAt, key.generation());
                cursors.update(before, next);
                // Native task claims are not rescheduled while RUNNING; commit a distinct successor
                // atomically.
                tasks.submit(TaskSubmission.scheduled(
                        TYPE, new PaymentRecoveryKey(next.paymentId(), next.generation()).bizId(), next.dueAt()));
                return RecoveryHandlingOutcome.CONTINUED;
            }
        });
    }

    private LocalDateTime requireCurrentClaim(TaskExecution task) {
        var registered =
                tasks.find(task.taskType(), task.bizId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        RecoveryTaskProtocol.requireClaim(task.taskType(), task, registered, LocalDateTime.now(clock));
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

    private PaymentRecoveryCursor cursor(PaymentRecoveryKey key) {
        var value = cursors.lock(key.paymentId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        return value;
    }

    private StoredPaymentAcceptance lockPayment(String paymentId) {
        var accepted = payments.find(paymentId).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        return locks.lock(paymentId, accepted.callerServiceId()).payment();
    }

    private boolean terminal(StoredPaymentAcceptance payment) {
        return PaymentExecutionService.terminal(payment.payment().state());
    }

    private void writable() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new CommonException(INVALID_STATE);
        }
    }
}
