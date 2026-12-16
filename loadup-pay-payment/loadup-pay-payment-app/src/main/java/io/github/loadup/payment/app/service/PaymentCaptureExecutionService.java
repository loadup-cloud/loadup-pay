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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.payment.app.converter.PaymentCaptureConverter;
import io.github.loadup.payment.app.port.OutboundCallDeadline;
import io.github.loadup.payment.app.port.PaymentCaptureReader;
import io.github.loadup.payment.client.enums.PaymentCaptureState;
import io.github.loadup.payment.client.support.PaymentCaptureContentHash;
import io.github.loadup.payment.domain.gateway.PaymentCaptureGateway;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Runs one reconciliation statement capture against a channel. */
@Service
public class PaymentCaptureExecutionService {
    public static final String TYPE = "payment.reconciliation.capture";
    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);
    private final PaymentCaptureGateway captures;
    private final PaymentCaptureReader reader;
    private final PaymentAcceptanceTransactions transactions;
    private final PaymentCaptureConverter converter;
    private final TaskTemplate tasks;
    private final OutboundCallDeadline deadline;
    private final Clock clock;
    private final int timeoutSeconds;
    private final String evidenceConsumer;

    public PaymentCaptureExecutionService(
            PaymentCaptureGateway captures,
            PaymentCaptureReader reader,
            PaymentAcceptanceTransactions transactions,
            PaymentCaptureConverter converter,
            TaskTemplate tasks,
            OutboundCallDeadline deadline,
            Clock clock,
            @Value("${loadup.modules.payment.evidence.source-read-timeout-seconds:10}") int timeoutSeconds,
            @Value("${loadup.modules.payment.evidence.consumer-service-id:}") String evidenceConsumer) {
        if (timeoutSeconds < 1 || timeoutSeconds > 60) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        this.captures = captures;
        this.reader = reader;
        this.transactions = transactions;
        this.converter = converter;
        this.tasks = tasks;
        this.deadline = deadline;
        this.clock = clock;
        this.timeoutSeconds = timeoutSeconds;
        this.evidenceConsumer = evidenceConsumer.isBlank() ? null : DomainChecks.id(evidenceConsumer);
    }

    public void handle(TaskExecution task) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || task == null
                || !TYPE.equals(task.taskType())
                || task.status() != TaskStatus.RUNNING
                || task.bizId() == null
                || task.id() == null
                || task.attempts() < 1) {
            throw new CommonException(INVALID_STATE);
        }
        var actual = tasks.find(TYPE, task.bizId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        if (!Objects.equals(actual.id(), task.id())
                || !TYPE.equals(actual.taskType())
                || !Objects.equals(actual.bizId(), task.bizId())
                || actual.status() != TaskStatus.RUNNING
                || actual.attempts() != task.attempts()
                || actual.maxAttempts() != task.maxAttempts()
                || actual.maxAttempts() < actual.attempts()
                || actual.nextExecuteAt() == null
                || !Objects.equals(actual.nextExecuteAt(), task.nextExecuteAt())
                || actual.nextExecuteAt().isAfter(LocalDateTime.now(clock))
                || actual.leaseUntil() == null
                || !actual.leaseUntil().isAfter(LocalDateTime.now(clock))) {
            throw new CommonException(INVALID_STATE);
        }
        var original = transactions.readSnapshot(
                () -> captures.find(task.bizId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID)));
        if (!original.callerServiceId().equals(evidenceConsumer)) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        if (original.state() != PaymentCaptureState.INIT) {
            return;
        }
        if (!original.scope().systemZone().equals(clock.getZone().getId())) {
            throw new CommonException(INVALID_STATE);
        }
        var read = deadline.within(
                callBudget(actual.leaseUntil()),
                () -> transactions.readSnapshot(timeoutSeconds, () -> reader.read(original.scope())));
        String hash = read.blocker() == null
                ? PaymentCaptureContentHash.compute(
                        original.id(),
                        original.scope().channel(),
                        original.scope().accountScopeHash(),
                        original.scope().billDate(),
                        original.scope().statementProfile(),
                        original.scope().systemZone(),
                        converter.offset(read.startedAt(), original.scope().systemZone()),
                        converter.offset(read.finishedAt(), original.scope().systemZone()),
                        read.lines().stream()
                                .map(line ->
                                        converter.toDTO(line, original.scope().systemZone()))
                                .toList())
                : null;
        transactions.writeLocal(() -> {
            var current = captures.lock(original.id()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            if (current.state() != PaymentCaptureState.INIT) {
                return false;
            }
            if (!current.equals(original)) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            captures.complete(original, original.complete(read, hash), read);
            return true;
        });
    }

    private Duration callBudget(LocalDateTime leaseUntil) {
        var remainingLease = Duration.between(now(), leaseUntil);
        if (remainingLease.compareTo(LEASE_COMMIT_RESERVE) <= 0) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        var leaseBudget = remainingLease.minus(LEASE_COMMIT_RESERVE);
        var policyBudget = Duration.ofSeconds(timeoutSeconds);
        return leaseBudget.compareTo(policyBudget) < 0 ? leaseBudget : policyBudget;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }
}
