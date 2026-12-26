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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.NOT_FOUND;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.VERSION_CONFLICT;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskResultCodeEnum;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.payment.app.converter.PaymentRecoveryOperationsConverter;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.app.model.PaymentRecoveryInspection;
import io.github.loadup.payment.app.port.FailedRecoveryTaskReader;
import io.github.loadup.payment.app.security.PaymentActor;
import io.github.loadup.payment.app.security.PaymentActorProvider;
import io.github.loadup.payment.client.command.PaymentRecoveryRetryCommand;
import io.github.loadup.payment.client.dto.PaymentFailedRecoveryPageDTO;
import io.github.loadup.payment.client.dto.PaymentRecoveryRetryDTO;
import io.github.loadup.payment.client.dto.PaymentRecoveryTaskDTO;
import io.github.loadup.payment.client.enums.PaymentRecoveryKind;
import io.github.loadup.payment.client.facade.PaymentRecoveryOperationsFacade;
import io.github.loadup.payment.client.query.PaymentFailedRecoveryQuery;
import io.github.loadup.payment.client.query.PaymentRecoveryTaskQuery;
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentRecoveryGateway;
import io.github.loadup.payment.domain.gateway.PaymentRecoveryRetryGateway;
import io.github.loadup.payment.domain.gateway.RefundRecoveryGateway;
import io.github.loadup.payment.domain.model.PaymentRecoveryKey;
import io.github.loadup.payment.domain.model.PaymentRecoveryRetryReceipt;
import io.github.loadup.payment.domain.model.RefundRecoveryKey;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Operational native FAILED retry, separate from original collection/refund execution rights and
 * evidence.
 */
@Service
public class PaymentRecoveryOperationsService implements PaymentRecoveryOperationsFacade {
    private final PaymentActorProvider actors;
    private final PaymentRecoveryRetryGateway receipts;
    private final PaymentAcceptanceGateway payments;
    private final PaymentExecutionLocks paymentLocks;
    private final PaymentRecoveryGateway paymentCursors;
    private final ChannelRefundExecutionGateway refunds;
    private final RefundRecoveryGateway refundCursors;
    private final TaskTemplate tasks;
    private final FailedRecoveryTaskReader failedTasks;
    private final PaymentRecoveryOperationsConverter converter;
    private final PaymentAcceptanceTransactions transactions;
    private final IdGenerator ids;
    private final Validator validator;
    private final Clock clock;
    private final String operationsService;

    public PaymentRecoveryOperationsService(
            PaymentActorProvider actors,
            PaymentRecoveryRetryGateway receipts,
            PaymentAcceptanceGateway payments,
            PaymentExecutionLocks paymentLocks,
            PaymentRecoveryGateway paymentCursors,
            ChannelRefundExecutionGateway refunds,
            RefundRecoveryGateway refundCursors,
            TaskTemplate tasks,
            FailedRecoveryTaskReader failedTasks,
            PaymentRecoveryOperationsConverter converter,
            PaymentAcceptanceTransactions transactions,
            IdGenerator ids,
            Validator validator,
            Clock clock,
            @Value("${loadup.modules.payment.recovery-operations-service-id:pay-ops}") String operationsService) {
        this.actors = actors;
        this.receipts = receipts;
        this.payments = payments;
        this.paymentLocks = paymentLocks;
        this.paymentCursors = paymentCursors;
        this.refunds = refunds;
        this.refundCursors = refundCursors;
        this.tasks = tasks;
        this.failedTasks = failedTasks;
        this.converter = converter;
        this.transactions = transactions;
        this.ids = ids;
        this.validator = validator;
        this.clock = clock;
        this.operationsService = DomainChecks.id(operationsService);
    }

    @Override
    public PaymentFailedRecoveryPageDTO failed(PaymentFailedRecoveryQuery query) {
        actor("read");
        validate(query);
        if (query.afterTaskId() != null) {
            identifier(query.afterTaskId());
        }
        return transactions.readSnapshot(() -> {
            int limit = query.limit();
            var rows = failedTasks.find(query.kind(), query.afterTaskId(), limit + 1, LocalDateTime.now(clock));
            var items = rows.stream().limit(limit).map(converter::toDTO).toList();
            return new PaymentFailedRecoveryPageDTO(
                    items, rows.size() > limit ? items.getLast().nativeTaskId() : null);
        });
    }

    @Override
    public PaymentRecoveryTaskDTO detail(PaymentRecoveryTaskQuery query) {
        actor("read");
        validate(query);
        identifier(query.subjectId());
        return transactions.readSnapshot(
                () -> converter.toDTO(readInspection(query.kind(), query.subjectId(), query.generation())));
    }

    @Override
    public PaymentRecoveryRetryDTO retry(PaymentRecoveryRetryCommand command, String operatorId) {
        var actor = actor("retry");
        boolean admin = "admin".equals(actor.serviceId());
        if (admin != (operatorId != null)) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        if (admin) {
            identifier(operatorId);
        }
        validate(command);
        identifier(command.subjectId());
        try {
            DomainChecks.id(command.expectedTaskId());
        } catch (DomainViolation invalid) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var expectedAt = BusinessTime.local(command.expectedNextExecuteAt());
        if (expectedAt.getNano() % 1000 != 0 || expectedAt.getYear() < 1970 || expectedAt.getYear() > 9998) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        String scope = DigestUtils.sha256(JsonUtil.toJson(List.of("payment-recovery-operator-v1", actor.serviceId())));
        String digest = DigestUtils.sha256(JsonUtil.toJson(List.of(
                "payment-recovery-retry-v1",
                scope,
                admin ? operatorId : "",
                command.kind().name(),
                command.subjectId(),
                command.generation(),
                command.expectedTaskId(),
                command.expectedAttempts(),
                expectedAt.toString(),
                command.requestKey(),
                command.reason())));
        return transactions.guarded(() -> {
            var known = receipts.find(scope, command.requestKey());
            if (known.isPresent()) {
                return replay(actor, known.get(), scope, digest);
            }
            return transactions.writeLocal(() -> {
                var existing = receipts.find(scope, command.requestKey());
                if (existing.isPresent()) {
                    return replay(actor, existing.get(), scope, digest);
                }
                var inspection = lockForRetry(command.kind(), command.subjectId(), command.generation());
                // Serializes competing retry requests for the same order; the ledger uniqueness
                // also covers cross-order
                // key reuse.
                existing = receipts.find(scope, command.requestKey());
                if (existing.isPresent()) {
                    return replay(actor, existing.get(), scope, digest);
                }
                var task = inspection.task();
                if (!task.id().equals(command.expectedTaskId())
                        || task.attempts() != command.expectedAttempts()
                        || !task.nextExecuteAt().equals(expectedAt)) {
                    throw new CommonException(VERSION_CONFLICT);
                }
                if (task.status() != TaskStatus.FAILED) {
                    throw new CommonException(INVALID_STATE);
                }
                String result = "NO_LONGER_NEEDED";
                if (inspection.businessCurrent()) {
                    if (!inspection.retryable()) {
                        throw new CommonException(INVALID_STATE);
                    }
                    try {
                        tasks.retryFailed(task.id(), admin ? operatorId : actor.serviceId(), command.reason());
                    } catch (CommonException changed) {
                        if (changed.getResultCode() == TaskResultCodeEnum.INVALID_STATE) {
                            throw new CommonException(CONCURRENT_UPDATE);
                        }
                        throw changed;
                    }
                    result = "RETRIED";
                }
                var receipt = converter.toReceipt(
                        ids.generate(),
                        command,
                        actor,
                        operatorId,
                        inspection,
                        scope,
                        digest,
                        result,
                        LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS));
                receipts.insert(receipt);
                return converter.toDTO(receipt);
            });
        });
    }

    private PaymentRecoveryInspection lockForRetry(PaymentRecoveryKind kind, String subject, long generation) {
        if (kind.isDelivery()) {
            if (!failedTasks.lockDelivery(kind, subject)) {
                throw new CommonException(NOT_FOUND);
            }
            return delivery(kind, subject, generation);
        }
        final String orderId;
        final long cursorGeneration;
        final LocalDateTime dueAt;
        final boolean completed;
        final boolean terminal;
        switch (kind) {
            case COLLECTION -> {
                var initial = payments.find(subject).orElseThrow(() -> new CommonException(NOT_FOUND));
                // The persisted calling service only validates the original binding; it is not the
                // operator's
                // authority.
                var original =
                        paymentLocks.lock(subject, initial.callerServiceId()).payment();
                if (!original.payment().id().equals(subject)
                        || !original.payment()
                                .orderId()
                                .equals(initial.payment().orderId())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                var cursor = paymentCursors.lock(subject).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                if (!cursor.paymentId().equals(subject)) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                orderId = original.payment().orderId();
                cursorGeneration = cursor.generation();
                dueAt = cursor.dueAt();
                completed = cursor.completed();
                terminal = PaymentExecutionService.terminal(original.payment().state());
            }
            case REFUND_CHILD -> {
                var original = refunds.lock(subject);
                var cursor = refundCursors.lock(subject).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                if (!cursor.refundId().equals(subject)) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                orderId = original.orderId();
                cursorGeneration = cursor.generation();
                dueAt = cursor.dueAt();
                completed = cursor.completed();
                terminal = original.refund().terminal();
            }
            default -> throw new CommonException(INVALID_ARGUMENT);
        }
        return inspection(
                kind, subject, generation, new RecoveryView(orderId, cursorGeneration, dueAt, completed, terminal));
    }

    /**
     * Nonlocking reads only. Snapshot isolation, not execution locks, supplies the bounded
     * multi-table view.
     */
    private PaymentRecoveryInspection readInspection(PaymentRecoveryKind kind, String subject, long generation) {
        if (kind.isDelivery()) {
            return delivery(kind, subject, generation);
        }
        final RecoveryView view;
        switch (kind) {
            case COLLECTION -> {
                var original = payments.find(subject).orElseThrow(() -> new CommonException(NOT_FOUND));
                var cursor = paymentCursors.find(subject).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                if (!subject.equals(original.payment().id()) || !subject.equals(cursor.paymentId())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                view = new RecoveryView(
                        original.payment().orderId(),
                        cursor.generation(),
                        cursor.dueAt(),
                        cursor.completed(),
                        PaymentExecutionService.terminal(original.payment().state()));
            }
            case REFUND_CHILD -> {
                var original = refunds.find(subject).orElseThrow(() -> new CommonException(NOT_FOUND));
                var cursor = refundCursors.find(subject).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                if (!subject.equals(cursor.refundId())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                view = new RecoveryView(
                        original.orderId(),
                        cursor.generation(),
                        cursor.dueAt(),
                        cursor.completed(),
                        original.refund().terminal());
            }
            default -> throw new CommonException(INVALID_ARGUMENT);
        }
        return inspection(kind, subject, generation, view);
    }

    private PaymentRecoveryInspection refundDelivery(TaskExecution task, PaymentRecoveryKind kind) {
        final ChannelRefundExecutionDTO event;
        try {
            event = JsonUtil.fromJson(task.payload(), ChannelRefundExecutionDTO.class);
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID, invalid);
        }
        if (event == null || !(event.executionId() + "." + event.version()).equals(task.bizId())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var latest = refunds.find(event.executionId())
                .orElseThrow(() -> new CommonException(SNAPSHOT_INVALID))
                .snapshot();
        if (event.version() > latest.version()
                || !latest.executionId().equals(event.executionId())
                || !latest.refundAllocationId().equals(event.refundAllocationId())
                || !latest.refundRequestId().equals(event.refundRequestId())
                || !latest.paymentId().equals(event.paymentId())
                || !latest.orderId().equals(event.orderId())
                || !latest.payeeMerchantId().equals(event.payeeMerchantId())
                || latest.amountMinor() != event.amountMinor()
                || !latest.currency().equals(event.currency())
                || event.version() == latest.version() && !latest.equals(event)
                || event.version() < latest.version() && event.evidenceId() != null) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        boolean current = task.status() != TaskStatus.SUCCEEDED && task.status() != TaskStatus.CANCELLED;
        return new PaymentRecoveryInspection(
                kind,
                task.id(),
                0,
                latest.orderId(),
                task,
                current,
                task.status() == TaskStatus.FAILED && !LocalDateTime.now(clock).isBefore(task.nextExecuteAt()));
    }

    private PaymentRecoveryInspection delivery(PaymentRecoveryKind kind, String nativeTaskId, long generation) {
        if (generation != 0) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var task = tasks.find(nativeTaskId)
                .filter(row -> PaymentDeliveryRoutes.replayRoutes(kind).contains(row.taskType()))
                .orElseThrow(() -> new CommonException(NOT_FOUND));
        if (!nativeTaskId.equals(task.id())
                || task.payload() == null
                || task.status() == null
                || task.nextExecuteAt() == null) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if (PaymentDeliveryRoutes.REFUND_ACQUIRE.equals(task.taskType())) {
            return refundDelivery(task, kind);
        }
        String orderId;
        try {
            var envelope = JsonUtil.readTree(task.payload());
            if (!"payment".equals(envelope.path("producer").asString())
                    || !task.bizId().equals(envelope.path("deliveryId").asString())
                    || envelope.path("schemaVersion").asInt() != 1) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            orderId = DomainChecks.id(envelope.path("data").path("orderId").asString());
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID, invalid);
        }
        boolean current = task.status() != TaskStatus.SUCCEEDED && task.status() != TaskStatus.CANCELLED;
        return new PaymentRecoveryInspection(
                kind,
                nativeTaskId,
                0,
                orderId,
                task,
                current,
                task.status() == TaskStatus.FAILED && !LocalDateTime.now(clock).isBefore(task.nextExecuteAt()));
    }

    private PaymentRecoveryInspection inspection(
            PaymentRecoveryKind kind, String subject, long generation, RecoveryView view) {
        if (generation > view.generation() || view.completed() && !view.terminal()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        String type = kind == PaymentRecoveryKind.COLLECTION ? PaymentRecoveryService.TYPE : RefundRecoveryService.TYPE;
        String bizId = kind == PaymentRecoveryKind.COLLECTION
                ? new PaymentRecoveryKey(subject, generation).bizId()
                : new RefundRecoveryKey(subject, generation).bizId();
        var registered = tasks.find(type, bizId);
        if (registered.isEmpty() && kind == PaymentRecoveryKind.COLLECTION && generation == 0) {
            type = PaymentRecoveryService.INITIAL_TYPE;
            registered = tasks.find(type, bizId);
        }
        var task = registered.orElseThrow(() -> new CommonException(NOT_FOUND));
        if (!type.equals(task.taskType())
                || !bizId.equals(task.bizId())
                || task.status() == null
                || task.nextExecuteAt() == null
                || generation == view.generation() && task.nextExecuteAt().isBefore(view.dueAt())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        boolean current = generation == view.generation() && !view.completed() && !view.terminal();
        return new PaymentRecoveryInspection(
                kind,
                subject,
                generation,
                view.orderId(),
                task,
                current,
                current
                        && task.status() == TaskStatus.FAILED
                        && !LocalDateTime.now(clock).isBefore(task.nextExecuteAt()));
    }

    private PaymentRecoveryRetryDTO replay(
            PaymentActor actor, PaymentRecoveryRetryReceipt receipt, String scope, String digest) {
        if (!actor.serviceId().equals(receipt.callerServiceId()) || !scope.equals(receipt.callerScopeHash())) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        if (!digest.equals(receipt.requestDigest())) {
            throw new CommonException(IDEMPOTENCY_CONFLICT);
        }
        return converter.toDTO(receipt);
    }

    private PaymentActor actor(String action) {
        var actor = actors.current();
        boolean allowed = "admin".equals(actor.serviceId())
                ? actor.permissions().contains("pay:admin:payment:recovery:" + action)
                : operationsService.equals(actor.serviceId())
                        && actor.permissions().contains("pay:payment:recovery:" + action);
        if (!allowed) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        return actor;
    }

    private void validate(Object value) {
        if (value == null || !validator.validate(value).isEmpty()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
    }

    private void identifier(String subject) {
        try {
            DomainChecks.id(subject);
        } catch (DomainViolation invalid) {
            throw new CommonException(INVALID_ARGUMENT);
        }
    }

    private record RecoveryView(
            String orderId, long generation, LocalDateTime dueAt, boolean completed, boolean terminal) {
        @Override
        public String toString() {
            return ToStringAsJson.reflectionToString(this);
        }
    }
}
