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
package io.github.loadup.acquire.app.service;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.acquire.app.port.MerchantNotificationTransport;
import io.github.loadup.acquire.domain.gateway.MerchantNotificationGateway;
import io.github.loadup.acquire.domain.model.MerchantNotificationDelivery;
import io.github.loadup.acquire.domain.model.MerchantNotificationKey;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.task.GuardedTaskHandler;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskLeaseGuard;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Native leases wake durable attempt generations; delivery is at least once and never changes the
 * event body.
 */
@Service
public class MerchantNotificationService implements GuardedTaskHandler {
    public static final String TYPE = "pay.acquire.merchant-notification";
    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);
    private final MerchantNotificationGateway deliveries;
    private final MerchantNotificationTransport transport;
    private final TaskTemplate tasks;
    private final OrderCreationTransactions transactions;
    private final Clock clock;

    public MerchantNotificationService(
            MerchantNotificationGateway deliveries,
            MerchantNotificationTransport transport,
            TaskTemplate tasks,
            OrderCreationTransactions transactions,
            Clock clock) {
        this.deliveries = deliveries;
        this.transport = transport;
        this.tasks = tasks;
        this.transactions = transactions;
        this.clock = clock;
    }

    private final java.util.Set<String> activeMerchants = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @Override
    public boolean supportsConcurrentExecution() {
        return true;
    }

    @Override
    public String taskType() {
        return TYPE;
    }

    @Override
    public void handle(TaskExecution task, TaskLeaseGuard guard) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        if (task == null || !TYPE.equals(task.taskType())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        final MerchantNotificationKey key;
        try {
            key = MerchantNotificationKey.parse(task.bizId());
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var nativeTask = tasks.find(TYPE, task.bizId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        var at = now();
        if (!task.id().equals(nativeTask.id())
                || !TYPE.equals(nativeTask.taskType())
                || !task.bizId().equals(nativeTask.bizId())
                || task.nextExecuteAt() == null
                || !task.nextExecuteAt().equals(nativeTask.nextExecuteAt())
                || nativeTask.status() != TaskStatus.RUNNING
                || nativeTask.attempts() != task.attempts()
                || nativeTask.leaseUntil() == null
                || !at.isBefore(nativeTask.leaseUntil())
                || at.isBefore(nativeTask.nextExecuteAt())) {
            throw new CommonException(INVALID_STATE);
        }
        var permit = new java.util.concurrent.atomic.AtomicReference<String>();
        try {
            deliver(task, guard, key, nativeTask, permit);
        } finally {
            if (permit.get() != null) {
                activeMerchants.remove(permit.get());
            }
        }
    }

    private void deliver(
            TaskExecution task,
            TaskLeaseGuard guard,
            MerchantNotificationKey key,
            TaskExecution nativeTask,
            java.util.concurrent.atomic.AtomicReference<String> permit) {
        var sending = transactions
                .writeLocal(() -> {
                    var before =
                            deliveries.lock(key.deliveryId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                    if (before.finished() || key.sequence() < before.rowVersion()) {
                        return Optional.<MerchantNotificationDelivery>empty();
                    }
                    if (key.sequence() != before.rowVersion()
                            || task.nextExecuteAt().isBefore(before.nextAttemptAt())) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    guard.lock();
                    if (!canReserve(before, nativeTask, now())) {
                        return Optional.<MerchantNotificationDelivery>empty();
                    }
                    transport.preflight(before);
                    String route = transport.fingerprint(before);
                    if (route == null
                            || before.routeFingerprint() != null
                                    && !before.routeFingerprint().equals(route)) {
                        throw new CommonException(DEPENDENCY_UNAVAILABLE);
                    }
                    // Lock waits and route resolution can use up the original lease.
                    var startedAt = now();
                    if (!canReserve(before, nativeTask, startedAt)) {
                        return Optional.<MerchantNotificationDelivery>empty();
                    }
                    boolean acquired = activeMerchants.add(before.payeeMerchantId());
                    if (acquired) {
                        permit.set(before.payeeMerchantId());
                    }
                    var next = acquired ? before.begin(startedAt, route) : before.defer(startedAt);
                    deliveries.update(before, next);
                    tasks.submit(TaskSubmission.scheduled(
                            TYPE,
                            new MerchantNotificationKey(next.id(), next.rowVersion()).bizId(),
                            next.nextAttemptAt()));
                    return acquired ? Optional.of(next) : Optional.<MerchantNotificationDelivery>empty();
                })
                .orElse(null);
        if (sending == null) {
            return;
        }
        var atSend = now();
        var budget = leaseBudget(atSend, nativeTask);
        // nextAttemptAt is capped at expiresAt. Never send after the successor becomes eligible.
        var window = Duration.between(atSend, sending.nextAttemptAt());
        if (window.compareTo(budget) < 0) {
            budget = window;
        }
        var policyBudget = Duration.ofMillis(sending.policy().timeoutMillis());
        if (budget.compareTo(policyBudget) > 0) {
            budget = policyBudget;
        }
        boolean acknowledged = budget.isPositive() && send(sending, budget);
        transactions.writeLocal(() -> {
            var current = deliveries.lock(key.deliveryId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            if (current.finished() || !current.sameWindowAs(sending)) {
                return Boolean.TRUE;
            }
            if (!current.eventId().equals(sending.eventId())
                    || !current.bodyDigest().equals(sending.bodyDigest())
                    || current.attemptCount() < sending.attemptCount()) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var completedAt = now();
            if (current.expired(completedAt)) {
                deliveries.update(current, current.exhaust());
            } else if (acknowledged) {
                deliveries.update(current, current.acknowledge(completedAt));
            } else if (current.attemptCount() == sending.attemptCount()
                    && current.attemptCount() >= current.policy().retryMaxAttempts()) {
                // A late failure from an earlier attempt must not exhaust the current sender.
                deliveries.update(current, current.exhaust());
            }
            return Boolean.TRUE;
        });
    }

    private boolean canReserve(MerchantNotificationDelivery delivery, TaskExecution task, LocalDateTime at) {
        if (delivery.expired(at) || delivery.attemptCount() >= delivery.policy().retryMaxAttempts()) {
            deliveries.update(delivery, delivery.exhaust());
            return false;
        }
        // Retry the native task without consuming a merchant permit or registering a successor.
        if (!leaseBudget(at, task).isPositive()) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        return true;
    }

    private static Duration leaseBudget(LocalDateTime at, TaskExecution task) {
        return Duration.between(at, task.leaseUntil()).minus(LEASE_COMMIT_RESERVE);
    }

    private boolean send(MerchantNotificationDelivery sending, Duration budget) {
        try {
            return transport.send(sending, budget);
        } catch (RuntimeException unavailable) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
            return false;
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }
}
