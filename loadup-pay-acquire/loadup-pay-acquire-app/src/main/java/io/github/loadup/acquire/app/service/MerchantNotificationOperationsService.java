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

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.NOT_FOUND;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.VERSION_CONFLICT;

import io.github.loadup.acquire.app.converter.MerchantNotificationQueryConverter;
import io.github.loadup.acquire.app.model.MerchantNotificationWakeDecision;
import io.github.loadup.acquire.app.security.MerchantNotificationAccess;
import io.github.loadup.acquire.app.security.MerchantNotificationActor;
import io.github.loadup.acquire.client.command.MerchantNotificationWakeCommand;
import io.github.loadup.acquire.client.dto.MerchantNotificationWakeDTO;
import io.github.loadup.acquire.client.enums.MerchantNotificationState;
import io.github.loadup.acquire.client.facade.MerchantNotificationOperationsFacade;
import io.github.loadup.acquire.client.query.MerchantNotificationWakePageQuery;
import io.github.loadup.acquire.domain.gateway.MerchantNotificationGateway;
import io.github.loadup.acquire.domain.gateway.MerchantNotificationWakeGateway;
import io.github.loadup.acquire.domain.model.MerchantNotificationDelivery;
import io.github.loadup.acquire.domain.model.MerchantNotificationKey;
import io.github.loadup.acquire.domain.model.MerchantNotificationWakeReceipt;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.task.TaskResultCodeEnum;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Audited native-task recovery within the original delivery policy; contains no HTTP sending path.
 */
@Service
public class MerchantNotificationOperationsService implements MerchantNotificationOperationsFacade {
    private final MerchantNotificationAccess access;
    private final MerchantNotificationGateway deliveries;
    private final MerchantNotificationWakeGateway receipts;
    private final TaskTemplate tasks;
    private final MerchantNotificationQueryConverter converter;
    private final OrderCreationTransactions transactions;
    private final IdGenerator ids;
    private final Validator validator;
    private final Clock clock;

    public MerchantNotificationOperationsService(
            MerchantNotificationAccess access,
            MerchantNotificationGateway deliveries,
            MerchantNotificationWakeGateway receipts,
            TaskTemplate tasks,
            MerchantNotificationQueryConverter converter,
            OrderCreationTransactions transactions,
            IdGenerator ids,
            Validator validator,
            Clock clock) {
        this.access = access;
        this.deliveries = deliveries;
        this.receipts = receipts;
        this.tasks = tasks;
        this.converter = converter;
        this.transactions = transactions;
        this.ids = ids;
        this.validator = validator;
        this.clock = clock;
    }

    @Override
    public MerchantNotificationWakeDTO wake(MerchantNotificationWakeCommand command) {
        return operate(command, false);
    }

    @Override
    public MerchantNotificationWakeDTO redeliverRefund(MerchantNotificationWakeCommand command) {
        return operate(command, true);
    }

    private MerchantNotificationWakeDTO operate(MerchantNotificationWakeCommand command, boolean redeliver) {
        var actor = access.operations();
        validate(command);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        String scope = DigestUtils.sha256(
                JsonUtil.toJson(List.of("notification-operator-v1", actor.principalType(), actor.principalId())));
        String digest = DigestUtils.sha256(JsonUtil.toJson(List.of(
                redeliver ? "notification-refund-redelivery-v1" : "notification-wake-v1",
                scope,
                command.id(),
                command.requestKey(),
                command.expectedVersion(),
                command.reason())));
        return transactions.guarded(() -> {
            DomainChecks.id(command.id());
            DomainChecks.text(command.requestKey(), 128);
            DomainChecks.text(command.reason(), 500);
            var known = receipts.find(scope, command.requestKey());
            if (known.isPresent()) {
                return replay(known.get(), actor, scope, digest);
            }
            return transactions.writeLocal(() -> {
                var locked = deliveries.lock(command.id());
                // READ COMMITTED sees the winner's receipt after waiting for its delivery lock.
                var existing = receipts.find(scope, command.requestKey());
                if (existing.isPresent()) {
                    return replay(existing.get(), actor, scope, digest);
                }
                var delivery = locked.orElseThrow(() -> new CommonException(NOT_FOUND));
                if (delivery.rowVersion() != command.expectedVersion()) {
                    throw new CommonException(VERSION_CONFLICT);
                }
                var at = now();
                var decision = redeliver
                        ? registerRefundRedelivery(delivery, at)
                        : resume(delivery, at, actor.principalId(), command.reason());
                var receipt =
                        converter.toReceipt(ids.generate(), command, delivery, actor, decision, scope, digest, at);
                receipts.insert(receipt);
                return converter.toDTO(receipt);
            });
        });
    }

    @Override
    public PageDTO<MerchantNotificationWakeDTO> wakes(MerchantNotificationWakePageQuery query) {
        var actor = access.operations();
        validate(query);
        return transactions.readSnapshot(() -> {
            DomainChecks.id(query.deliveryId());
            deliveries.find(query.deliveryId()).orElseThrow(() -> new CommonException(NOT_FOUND));
            return PageDTO.of(receipts.page(query.deliveryId(), query.page(), query.size())
                    .map(converter::toDTO));
        });
    }

    private MerchantNotificationWakeDecision registerRefundRedelivery(
            MerchantNotificationDelivery delivery, LocalDateTime at) {
        if (!delivery.refundNotification() || delivery.state() != MerchantNotificationState.EXHAUSTED) {
            throw new CommonException(INVALID_STATE);
        }
        var next = delivery.requeueRefund(at);
        deliveries.update(delivery, next);
        String taskId = tasks.submit(TaskSubmission.scheduled(
                MerchantNotificationService.TYPE,
                new MerchantNotificationKey(next.id(), next.rowVersion()).bizId(),
                next.nextAttemptAt()));
        return new MerchantNotificationWakeDecision("REGISTERED", taskId);
    }

    private MerchantNotificationWakeDecision resume(
            MerchantNotificationDelivery delivery, LocalDateTime at, String operator, String reason) {
        try {
            return schedule(delivery, at, operator, reason);
        } catch (CommonException failure) {
            if (failure.getResultCode() == TaskResultCodeEnum.INVALID_STATE) {
                throw new CommonException(CONCURRENT_UPDATE);
            }
            if (failure.getResultCode() == TaskResultCodeEnum.CONFLICT) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            throw failure;
        }
    }

    private MerchantNotificationWakeDecision schedule(
            MerchantNotificationDelivery delivery, LocalDateTime at, String operator, String reason) {
        if (delivery.state() == MerchantNotificationState.ACKED) {
            return new MerchantNotificationWakeDecision("ACKED", null);
        }
        if (delivery.expired(at)) {
            if (!delivery.finished()) {
                deliveries.update(delivery, delivery.exhaust());
            }
            return new MerchantNotificationWakeDecision("EXPIRED", null);
        }
        if (delivery.finished()) {
            return new MerchantNotificationWakeDecision("EXHAUSTED", null);
        }
        if (delivery.attemptCount() >= delivery.policy().retryMaxAttempts()) {
            // The final permit is committed before HTTP. Leave time for the in-flight ACK.
            if (at.isBefore(delivery.nextAttemptAt())) {
                return new MerchantNotificationWakeDecision("WAITING", null);
            }
            deliveries.update(delivery, delivery.exhaust());
            return new MerchantNotificationWakeDecision("EXHAUSTED", null);
        }
        if (at.isBefore(delivery.nextAttemptAt())) {
            return new MerchantNotificationWakeDecision("WAITING", null);
        }
        String key = new MerchantNotificationKey(delivery.id(), delivery.rowVersion()).bizId();
        var task = tasks.find(MerchantNotificationService.TYPE, key).orElse(null);
        boolean missing = task == null;
        if (missing) {
            String taskId = tasks.submit(
                    TaskSubmission.scheduled(MerchantNotificationService.TYPE, key, delivery.nextAttemptAt()));
            task = tasks.find(taskId).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        }
        if (task == null
                || task.status() == null
                || task.nextExecuteAt() == null
                || !MerchantNotificationService.TYPE.equals(task.taskType())
                || !key.equals(task.bizId())
                || task.nextExecuteAt().isBefore(delivery.nextAttemptAt())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        String result;
        switch (task.status()) {
            case PENDING -> result = missing ? "REGISTERED" : "PENDING";
            case RUNNING -> result = "RUNNING";
            case FAILED -> {
                tasks.retryFailed(task.id(), operator, reason);
                result = "RETRIED";
            }
            case CANCELLED -> {
                tasks.reschedule(task.id(), delivery.nextAttemptAt());
                result = "RESCHEDULED";
            }
            case SUCCEEDED -> throw new CommonException(SNAPSHOT_INVALID);
            default -> throw new CommonException(SNAPSHOT_INVALID);
        }
        return new MerchantNotificationWakeDecision(result, task.id());
    }

    private MerchantNotificationWakeDTO replay(
            MerchantNotificationWakeReceipt receipt, MerchantNotificationActor actor, String scope, String digest) {
        if (!scope.equals(receipt.callerScopeHash())
                || !actor.principalType().equals(receipt.principalType())
                || !actor.principalId().equals(receipt.principalId())) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        if (!receipt.requestDigest().equals(digest)) {
            throw new CommonException(IDEMPOTENCY_CONFLICT);
        }
        return converter.toDTO(receipt);
    }

    private void validate(Object value) {
        if (value == null || !validator.validate(value).isEmpty()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }
}
