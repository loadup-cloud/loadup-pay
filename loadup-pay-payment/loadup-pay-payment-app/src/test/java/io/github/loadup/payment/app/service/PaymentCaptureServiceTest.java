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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.payment.app.converter.PaymentCaptureConverter;
import io.github.loadup.payment.app.port.OutboundCallDeadline;
import io.github.loadup.payment.app.port.PaymentCaptureReader;
import io.github.loadup.payment.app.security.PaymentActor;
import io.github.loadup.payment.client.command.PaymentCaptureCreateCommand;
import io.github.loadup.payment.client.command.PaymentCaptureRetryCommand;
import io.github.loadup.payment.client.enums.PaymentCaptureBlocker;
import io.github.loadup.payment.client.enums.PaymentCaptureState;
import io.github.loadup.payment.client.enums.PaymentLedgerKind;
import io.github.loadup.payment.client.enums.PaymentLedgerStatus;
import io.github.loadup.payment.domain.gateway.PaymentCaptureGateway;
import io.github.loadup.payment.domain.model.PaymentCapture;
import io.github.loadup.payment.domain.model.PaymentCaptureRead;
import io.github.loadup.payment.domain.model.PaymentCaptureScope;
import io.github.loadup.payment.domain.model.PaymentLedgerLine;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentCaptureServiceTest {
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PaymentCaptureConverter.class.getPackageName());
    final PaymentCaptureConverter converter = context.getBean(PaymentCaptureConverter.class);
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final PaymentCaptureGateway captures = mock(PaymentCaptureGateway.class);
    final PaymentCaptureReader reader = mock(PaymentCaptureReader.class);
    final OutboundCallDeadline deadline = mock(OutboundCallDeadline.class);
    final TaskTemplate tasks = mock(TaskTemplate.class);
    final Tx manager = new Tx();
    final PaymentAcceptanceTransactions transactions = new PaymentAcceptanceTransactions(manager);
    final LocalDateTime at = LocalDateTime.of(2026, 10, 27, 12, 0);
    final Clock clock = Clock.fixed(at.atZone(ZoneId.of("Asia/Shanghai")).toInstant(), ZoneId.of("Asia/Shanghai"));
    final AtomicReference<PaymentActor> actor = new AtomicReference<>(new PaymentActor(
            "reconciliation",
            Set.of(
                    "pay:payment:reconciliation:capture:create",
                    "pay:payment:reconciliation:capture:read",
                    "pay:payment:reconciliation:capture:retry")));
    final AtomicReference<PaymentCapture> stored = new AtomicReference<>();
    final AtomicReference<TaskExecution> nativeTask = new AtomicReference<>();
    final PaymentCaptureCreateCommand command = new PaymentCaptureCreateCommand(
            "request",
            PaymentBrand.WECHAT,
            "a".repeat(64),
            at.toLocalDate().minusDays(1),
            PaymentCaptureScope.WECHAT_ALL);
    final PaymentCaptureService service = new PaymentCaptureService(
            actor::get,
            captures,
            transactions,
            tasks,
            converter,
            () -> "capture",
            validation.getValidator(),
            clock,
            "reconciliation");
    final PaymentCaptureExecutionService execution = new PaymentCaptureExecutionService(
            captures, reader, transactions, converter, tasks, deadline, clock, 7, "reconciliation");

    @BeforeEach
    void setup() {
        doAnswer(call -> ((Supplier<?>) call.getArgument(1)).get())
                .when(deadline)
                .within(any(), any());
        when(captures.findRequest(anyString(), anyString())).thenAnswer(call -> Optional.ofNullable(stored.get()));
        when(captures.find("capture")).thenAnswer(call -> Optional.ofNullable(stored.get()));
        when(captures.lock("capture")).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return Optional.ofNullable(stored.get());
        });
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    stored.set(call.getArgument(0));
                    return null;
                })
                .when(captures)
                .insert(any());
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertNotNull(stored.get());
                    TaskSubmission submission = call.getArgument(0);
                    assertEquals(PaymentCaptureExecutionService.TYPE, submission.taskType());
                    assertEquals("capture", submission.bizId());
                    assertEquals(at, submission.executeAt());
                    nativeTask.set(task(TaskStatus.PENDING, 0));
                    return nativeTask.get().id();
                })
                .when(tasks)
                .submit(ArgumentMatchers.any(TaskSubmission.class));
        when(tasks.find(PaymentCaptureExecutionService.TYPE, "capture"))
                .thenAnswer(call -> Optional.ofNullable(nativeTask.get()));
        doAnswer(call -> {
                    assertFalse(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
                    stored.set(call.getArgument(1));
                    return null;
                })
                .when(captures)
                .complete(any(), any(), any());
    }

    @AfterEach
    void close() {
        context.close();
        validation.close();
        TransactionSynchronizationManager.clear();
    }

    @Test
    void originalRequestAndNativeRegistrationShareTheWriteBoundaryAndReplayNeverReregisters() {
        var first = service.create(command);
        assertEquals("native", first.nativeTaskId());
        assertEquals(first, service.create(command));
        verify(tasks, times(1))
                .submit(ArgumentMatchers.eq(
                        TaskSubmission.scheduled(PaymentCaptureExecutionService.TYPE, "capture", at)));
        assertEquals(
                IDEMPOTENCY_CONFLICT,
                assertThrows(
                                CommonException.class,
                                () -> service.create(new PaymentCaptureCreateCommand(
                                        "request",
                                        command.channel(),
                                        "b".repeat(64),
                                        command.billDate(),
                                        command.statementProfile())))
                        .getResultCode());
        assertEquals(first, service.detail(new IdQuery("capture")));
        verifyNoInteractions(reader);
    }

    @Test
    void workerReadsOnceUnderBoundedReadonlyRrThenSealsOutsideTheReadTransaction() {
        service.create(command);
        nativeTask.set(task(TaskStatus.RUNNING, 1));
        var scope = stored.get().scope();
        var inDeadline = new AtomicBoolean();
        doAnswer(call -> {
                    inDeadline.set(true);
                    try {
                        return ((Supplier<?>) call.getArgument(1)).get();
                    } finally {
                        inDeadline.set(false);
                    }
                })
                .when(deadline)
                .within(any(), any());
        when(reader.read(scope)).thenAnswer(call -> {
            assertTrue(inDeadline.get());
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            assertEquals(TransactionDefinition.ISOLATION_REPEATABLE_READ, manager.isolation);
            assertEquals(7, manager.timeout);
            return new PaymentCaptureRead(
                    scope,
                    at,
                    at,
                    List.of(new PaymentLedgerLine(
                            1,
                            PaymentLedgerKind.PAYMENT,
                            "txn",
                            null,
                            "payment-request",
                            Money.ofMinor(100, "CNY"),
                            PaymentLedgerStatus.SUCCEEDED,
                            command.billDate().atTime(10, 0),
                            "payment",
                            "receipt",
                            2L)),
                    null,
                    null);
        });
        execution.handle(nativeTask.get());
        verify(deadline).within(ArgumentMatchers.eq(Duration.ofSeconds(7)), any());
        assertEquals(PaymentCaptureState.SEALED, stored.get().state());
        assertNotNull(stored.get().contentHash());
        execution.handle(nativeTask.get());
        verify(reader, times(1)).read(scope);
        verify(captures, times(1)).complete(any(), any(), any());
    }

    @Test
    void sourceReadBudgetIsCappedByRemainingLease() {
        service.create(command);
        var leaseLimited = task(TaskStatus.RUNNING, 1, at.plusNanos(4_750_000_000L));
        nativeTask.set(leaseLimited);
        var scope = stored.get().scope();
        when(reader.read(scope))
                .thenAnswer(call -> new PaymentCaptureRead(
                        scope, at, at, List.of(), PaymentCaptureBlocker.REFUND_ACCEPTANCE_MISSING, "refund"));
        execution.handle(leaseLimited);
        verify(deadline).within(ArgumentMatchers.eq(Duration.ofMillis(4_500)), any());
    }

    @Test
    void sourceReadIsSkippedWhenLeaseCannotCoverCommitReserve() {
        service.create(command);
        var insufficient = task(TaskStatus.RUNNING, 1, at.plusNanos(250_000_000L));
        nativeTask.set(insufficient);
        assertEquals(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> execution.handle(insufficient))
                        .getResultCode());
        verifyNoInteractions(reader);
    }

    @Test
    void blockedIsAFinalNonExportableResultAndStaleNativeMetadataDoesNotReadTheSource() {
        service.create(command);
        var running = task(TaskStatus.RUNNING, 1);
        nativeTask.set(task(TaskStatus.RUNNING, 2));
        assertEquals(
                INVALID_STATE,
                assertThrows(CommonException.class, () -> execution.handle(running))
                        .getResultCode());
        verifyNoInteractions(reader);
        nativeTask.set(running);
        when(reader.read(any()))
                .thenAnswer(call -> new PaymentCaptureRead(
                        stored.get().scope(),
                        at,
                        at,
                        List.of(),
                        PaymentCaptureBlocker.REFUND_ACCEPTANCE_MISSING,
                        "refund"));
        execution.handle(running);
        assertEquals(PaymentCaptureState.BLOCKED, stored.get().state());
        assertNull(stored.get().contentHash());
        assertNull(stored.get().paymentCount());
    }

    @Test
    void failedTaskRetryKeepsItsOriginalIdentityAndCannotRefreshAFinalCapture() {
        service.create(command);
        nativeTask.set(task(TaskStatus.FAILED, 8));
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    nativeTask.set(task(TaskStatus.PENDING, 0));
                    return null;
                })
                .when(tasks)
                .retryFailed(
                        ArgumentMatchers.eq("native"),
                        ArgumentMatchers.eq("reconciliation"),
                        ArgumentMatchers.eq("Explicit capture retry"));
        var original = stored.get();
        var result = service.retry(new PaymentCaptureRetryCommand("capture", "native"));
        assertEquals("PENDING", result.nativeStatus());
        assertEquals(original, stored.get());
        service.retry(new PaymentCaptureRetryCommand("capture", "native"));
        verify(tasks, times(1))
                .retryFailed(
                        ArgumentMatchers.eq("native"),
                        ArgumentMatchers.eq("reconciliation"),
                        ArgumentMatchers.eq("Explicit capture retry"));
        assertEquals(
                IDEMPOTENCY_CONFLICT,
                assertThrows(
                                CommonException.class,
                                () -> service.retry(new PaymentCaptureRetryCommand("capture", "different")))
                        .getResultCode());
    }

    @Test
    void exactServiceIdentityAndPermissionsAreBothRequiredAndTodaysBillCannotBeCaptured() {
        actor.set(new PaymentActor("other", actor.get().permissions()));
        assertEquals(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.create(command))
                        .getResultCode());
        actor.set(new PaymentActor("reconciliation", Set.of()));
        assertEquals(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> service.create(command))
                        .getResultCode());
        actor.set(new PaymentActor("reconciliation", Set.of("pay:payment:reconciliation:capture:create")));
        assertEquals(
                INVALID_ARGUMENT,
                assertThrows(
                                CommonException.class,
                                () -> service.create(new PaymentCaptureCreateCommand(
                                        "request",
                                        command.channel(),
                                        command.accountScopeHash(),
                                        at.toLocalDate(),
                                        command.statementProfile())))
                        .getResultCode());
        verifyNoInteractions(captures, tasks, reader);
    }

    TaskExecution task(TaskStatus status, int attempts) {
        return task(status, attempts, status == TaskStatus.RUNNING ? at.plusMinutes(1) : null);
    }

    TaskExecution task(TaskStatus status, int attempts, LocalDateTime leaseUntil) {
        return new TaskExecution(
                "native", PaymentCaptureExecutionService.TYPE, "capture", at, status, attempts, 8, leaseUntil, null);
    }

    static final class Tx extends AbstractPlatformTransactionManager {
        int isolation;
        int timeout;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object value, TransactionDefinition definition) {
            isolation = definition.getIsolationLevel();
            timeout = definition.getTimeout();
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {}

        @Override
        protected void doRollback(DefaultTransactionStatus status) {}
    }
}
