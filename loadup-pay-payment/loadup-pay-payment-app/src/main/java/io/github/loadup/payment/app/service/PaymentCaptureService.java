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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.NOT_FOUND;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.payment.app.converter.PaymentCaptureConverter;
import io.github.loadup.payment.app.security.PaymentActor;
import io.github.loadup.payment.app.security.PaymentActorProvider;
import io.github.loadup.payment.client.command.PaymentCaptureCreateCommand;
import io.github.loadup.payment.client.command.PaymentCaptureRetryCommand;
import io.github.loadup.payment.client.dto.PaymentCaptureDTO;
import io.github.loadup.payment.client.dto.PaymentLedgerLineDTO;
import io.github.loadup.payment.client.enums.PaymentCaptureState;
import io.github.loadup.payment.client.facade.PaymentCaptureFacade;
import io.github.loadup.payment.client.query.PaymentCaptureLinesQuery;
import io.github.loadup.payment.domain.gateway.PaymentCaptureGateway;
import io.github.loadup.payment.domain.model.PaymentCapture;
import io.github.loadup.payment.domain.model.PaymentCaptureScope;
import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Application service for reconciliation captures and their captured lines. */
@Service
public class PaymentCaptureService implements PaymentCaptureFacade {
    private final PaymentActorProvider actors;
    private final PaymentCaptureGateway captures;
    private final PaymentAcceptanceTransactions transactions;
    private final TaskTemplate tasks;
    private final PaymentCaptureConverter converter;
    private final IdGenerator ids;
    private final Validator validator;
    private final Clock clock;
    private final String evidenceConsumer;

    public PaymentCaptureService(
            PaymentActorProvider actors,
            PaymentCaptureGateway captures,
            PaymentAcceptanceTransactions transactions,
            TaskTemplate tasks,
            PaymentCaptureConverter converter,
            IdGenerator ids,
            Validator validator,
            Clock clock,
            @Value("${loadup.modules.payment.evidence.consumer-service-id:}") String evidenceConsumer) {
        this.actors = actors;
        this.captures = captures;
        this.transactions = transactions;
        this.tasks = tasks;
        this.converter = converter;
        this.ids = ids;
        this.validator = validator;
        this.clock = clock;
        this.evidenceConsumer = evidenceConsumer.isBlank() ? null : DomainChecks.id(evidenceConsumer);
    }

    @Override
    public PaymentCaptureDTO create(PaymentCaptureCreateCommand command) {
        validate(command);
        var actor = actor("create");
        var scope = transactions.guarded(() -> new PaymentCaptureScope(
                command.channel(),
                command.accountScopeHash(),
                command.billDate(),
                command.statementProfile(),
                clock.getZone().getId()));
        if (!command.billDate()
                .isBefore(OffsetDateTime.now(clock)
                        .withOffsetSameInstant(ZoneOffset.ofHours(8))
                        .toLocalDate())) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        String digest = digest(actor, command, scope.systemZone());
        return transactions.writeLocal(() -> {
            var existing = captures.findRequest(actor.serviceId(), command.requestKey());
            if (existing.isPresent()) {
                var value = authorized(actor, existing.get());
                if (!value.requestDigest().equals(digest)) {
                    throw new CommonException(IDEMPOTENCY_CONFLICT);
                }
                return present(value);
            }
            var value = PaymentCapture.init(ids.generate(), actor.serviceId(), command.requestKey(), digest, scope);
            captures.insert(value);
            tasks.submit(TaskSubmission.scheduled(
                    PaymentCaptureExecutionService.TYPE,
                    value.id(),
                    LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS)));
            return present(value);
        });
    }

    @Override
    public PaymentCaptureDTO retry(PaymentCaptureRetryCommand command) {
        validate(command);
        var actor = actor("retry");
        return transactions.writeLocal(() -> {
            var value = authorized(
                    actor, captures.lock(command.captureId()).orElseThrow(() -> new CommonException(NOT_FOUND)));
            var task = present(value);
            if (task.nativeTaskId() == null) {
                throw new CommonException(INVALID_STATE);
            }
            if (!command.expectedTaskId().equals(task.nativeTaskId())) {
                throw new CommonException(IDEMPOTENCY_CONFLICT);
            }
            if ("CANCELLED".equals(task.nativeStatus())) {
                throw new CommonException(INVALID_STATE);
            }
            if ("FAILED".equals(task.nativeStatus())) {
                try {
                    tasks.retryFailed(task.nativeTaskId(), actor.serviceId(), "Explicit capture retry");
                } catch (CommonException failure) {
                    throw new CommonException(INVALID_STATE);
                }
            }
            return present(value);
        });
    }

    @Override
    public PaymentCaptureDTO detail(IdQuery query) {
        validate(query);
        var actor = actor("read");
        return transactions.readSnapshot(() -> present(
                authorized(actor, captures.find(query.id()).orElseThrow(() -> new CommonException(NOT_FOUND)))));
    }

    @Override
    public PageDTO<PaymentLedgerLineDTO> lines(PaymentCaptureLinesQuery query) {
        validate(query);
        var actor = actor("read");
        return transactions.readSnapshot(() -> {
            var capture = authorized(
                    actor, captures.find(query.captureId()).orElseThrow(() -> new CommonException(NOT_FOUND)));
            if (capture.state() != PaymentCaptureState.SEALED) {
                throw new CommonException(INVALID_STATE);
            }
            var page = captures.page(capture, query.page(), query.size());
            if (page.page() != query.page()
                    || page.size() != query.size()
                    || page.total() != Math.addExact(capture.paymentCount(), capture.refundCount())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return PageDTO.of(
                    page.map(line -> converter.toDTO(line, capture.scope().systemZone())));
        });
    }

    private PaymentCaptureDTO present(PaymentCapture value) {
        var queued = tasks.find(PaymentCaptureExecutionService.TYPE, value.id());
        if (queued.isEmpty() && value.state() != PaymentCaptureState.INIT) {
            return converter.toDTO(value, null, TaskStatus.SUCCEEDED.name(), null, null);
        }
        var task = queued.orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        if (!value.id().equals(task.bizId()) || !PaymentCaptureExecutionService.TYPE.equals(task.taskType())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return converter.toDTO(value, task.id(), task.status().name(), task.attempts(), task.maxAttempts());
    }

    private PaymentCapture authorized(PaymentActor actor, PaymentCapture value) {
        if (!actor.serviceId().equals(value.callerServiceId())) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        return value;
    }

    private PaymentActor actor(String operation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        var actor = actors.current();
        if (actor == null
                || !actor.serviceId().equals(evidenceConsumer)
                || !actor.permissions().contains("pay:payment:reconciliation:capture:" + operation)) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        return actor;
    }

    private void validate(Object value) {
        if (value == null || !validator.validate(value).isEmpty()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
    }

    private String digest(PaymentActor actor, PaymentCaptureCreateCommand command, String zone) {
        var framed = new StringBuilder();
        for (var field : List.of(
                "payment-capture-request-v1",
                actor.serviceId(),
                command.requestKey(),
                command.channel().name(),
                command.accountScopeHash(),
                command.billDate().toString(),
                command.statementProfile(),
                zone)) {
            framed.append(field.getBytes(StandardCharsets.UTF_8).length)
                    .append(':')
                    .append(field);
        }
        return DigestUtils.sha256(framed.toString());
    }
}
