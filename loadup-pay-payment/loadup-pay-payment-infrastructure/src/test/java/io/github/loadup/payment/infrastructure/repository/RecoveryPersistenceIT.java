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
package io.github.loadup.payment.infrastructure.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.loadup.components.task.TaskDispatcher;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskHandler;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.components.testcontainers.annotation.ContainerType;
import io.github.loadup.components.testcontainers.annotation.EnableTestContainers;
import io.github.loadup.payment.app.service.PaymentAcceptanceTransactions;
import io.github.loadup.payment.app.service.PaymentRecoveryService;
import io.github.loadup.payment.domain.gateway.PaymentRecoveryGateway;
import io.github.loadup.payment.domain.gateway.PaymentRecoveryRetryGateway;
import io.github.loadup.payment.domain.model.PaymentRecoveryCursor;
import io.github.loadup.payment.domain.model.PaymentRecoveryKey;
import io.github.loadup.payment.domain.model.PaymentRecoveryRetryReceipt;
import io.github.loadup.payment.infrastructure.converter.PaymentRecoveryStorageConverter;
import io.github.loadup.testify.fixture.FixtureSession;
import io.github.loadup.testify.fixture.RowKey;
import io.github.loadup.testify.starter.fixture.TestifyTest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.PersistenceExceptionTranslationAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Real migration, generated Mapper, gateway and native-task boundaries; does not exercise financial
 * submission.
 */
@TestifyTest(classes = RecoveryPersistenceIT.Application.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnableTestContainers(value = ContainerType.POSTGRESQL, reuse = false)
@ExtendWith(DatabaseResetExtension.class)
class RecoveryPersistenceIT {
    private static final LocalDateTime AT = LocalDateTime.of(2026, 10, 26, 12, 0);
    private static final String AUDIT_TYPE = "pay.review.native-retry";
    private final PaymentRecoveryGateway cursors;
    private final PaymentRecoveryRetryGateway receipts;
    private final TaskTemplate tasks;
    private final TaskDispatcher dispatcher;
    private final PaymentAcceptanceTransactions transactions;

    @Autowired
    RecoveryPersistenceIT(
            PaymentRecoveryGateway cursors,
            PaymentRecoveryRetryGateway receipts,
            TaskTemplate tasks,
            TaskDispatcher dispatcher,
            PaymentAcceptanceTransactions transactions) {
        this.cursors = cursors;
        this.receipts = receipts;
        this.tasks = tasks;
        this.dispatcher = dispatcher;
        this.transactions = transactions;
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    private static String key(String subject, long generation) {
        return new PaymentRecoveryKey(subject, generation).bizId();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "Concurrent database step did not arrive");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    @Test
    void initialCursorAndNativeRegistrationRollBackTogether() {
        String tenant = id("tenant");
        String payment = id("payment");
        assertThrows(
                IllegalStateException.class,
                () -> transactions.writeLocal(() -> {
                    cursors.insert(PaymentRecoveryCursor.init(payment, AT));
                    tasks.submit(TaskSubmission.scheduled(PaymentRecoveryService.TYPE, key(payment, 0), AT));
                    throw new IllegalStateException("Injected after native registration");
                }));
        transactions.readSnapshot(() -> {
            assertTrue(cursors.find(payment).isEmpty());
            assertTrue(tasks.find(PaymentRecoveryService.TYPE, key(payment, 0)).isEmpty());
            return true;
        });
    }

    @Test
    void successorFailureCannotCommitOnlyTheCursorOrOnlyTheNewTask() {
        String tenant = id("tenant");
        String payment = id("payment");
        seed(tenant, payment);
        assertThrows(
                IllegalStateException.class,
                () -> transactions.writeLocal(() -> {
                    var before = cursors.lock(payment).orElseThrow();
                    var after = before.schedule(AT.plusSeconds(30), 0L);
                    cursors.update(before, after);
                    tasks.submit(TaskSubmission.scheduled(PaymentRecoveryService.TYPE, key(payment, 1), after.dueAt()));
                    throw new IllegalStateException("Injected before successor commit");
                }));
        transactions.readSnapshot(() -> {
            assertEquals(0L, cursors.find(payment).orElseThrow().generation());
            assertTrue(tasks.find(PaymentRecoveryService.TYPE, key(payment, 0)).isPresent());
            assertTrue(tasks.find(PaymentRecoveryService.TYPE, key(payment, 1)).isEmpty());
            return true;
        });
    }

    @Test
    void concurrentWorkersCanCommitOnlyOneSuccessorForTheOriginalGeneration(FixtureSession db) throws Exception {
        String tenant = id("tenant");
        String payment = id("payment");
        seed(tenant, payment);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<Boolean> advance = () -> {
                ready.countDown();
                await(start);
                return transactions.writeLocal(() -> {
                    var before = cursors.lock(payment).orElseThrow();
                    if (before.generation() != 0L) {
                        return false;
                    }
                    var after = before.schedule(AT.plusSeconds(30), 0L);
                    cursors.update(before, after);
                    tasks.submit(TaskSubmission.scheduled(PaymentRecoveryService.TYPE, key(payment, 1), after.dueAt()));
                    return true;
                });
            };
            var first = workers.submit(advance);
            var second = workers.submit(advance);
            await(ready);
            start.countDown();
            assertEquals(
                    1L,
                    Stream.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS))
                            .filter(Boolean::booleanValue)
                            .count());
        } finally {
            start.countDown();
        }
        transactions.readSnapshot(() -> {
            assertEquals(1L, cursors.find(payment).orElseThrow().generation());
            assertTrue(tasks.find(PaymentRecoveryService.TYPE, key(payment, 1)).isPresent());
            return true;
        });
        db.assertNow().expect(RowKey.of("payment_recovery_cursor", "id", payment), "generation", 1L);
    }

    @Test
    void readSnapshotDoesNotHoldTheCursorWriteLockAndKeepsItsOriginalMultiTableView() throws Exception {
        String tenant = id("tenant");
        String payment = id("payment");
        seed(tenant, payment);
        var observed = new CountDownLatch(1);
        var written = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var reader = workers.submit(() -> transactions.readSnapshot(() -> {
                assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
                assertEquals(0L, cursors.find(payment).orElseThrow().generation());
                assertTrue(
                        tasks.find(PaymentRecoveryService.TYPE, key(payment, 0)).isPresent());
                observed.countDown();
                await(written);
                assertEquals(0L, cursors.find(payment).orElseThrow().generation());
                assertTrue(
                        tasks.find(PaymentRecoveryService.TYPE, key(payment, 1)).isEmpty());
                return true;
            }));
            await(observed);
            var writer = workers.submit(() -> {
                try {
                    return transactions.writeLocal(() -> {
                        var before = cursors.lock(payment).orElseThrow();
                        var after = before.schedule(AT.plusSeconds(30), 0L);
                        cursors.update(before, after);
                        tasks.submit(
                                TaskSubmission.scheduled(PaymentRecoveryService.TYPE, key(payment, 1), after.dueAt()));
                        return true;
                    });
                } finally {
                    written.countDown();
                }
            });
            try {
                assertTrue(writer.get(5, TimeUnit.SECONDS));
                assertTrue(reader.get(5, TimeUnit.SECONDS));
            } finally {
                written.countDown();
            }
        } finally {
            written.countDown();
        }
        transactions.readSnapshot(() -> {
            assertEquals(1L, cursors.find(payment).orElseThrow().generation());
            assertTrue(tasks.find(PaymentRecoveryService.TYPE, key(payment, 1)).isPresent());
            return true;
        });
    }

    @Test
    void failedNativeRetryAndActualAuditGatewayHaveTheSameRollbackBoundary() {
        String tenant = id("tenant");
        String subject = id("payment");
        String request = id("operation");
        transactions.writeLocal(() -> tasks.submit(TaskSubmission.scheduled(AUDIT_TYPE, key(subject, 0), AT)));
        dispatcher.execute();
        var failed = transactions.readSnapshot(
                () -> tasks.find(AUDIT_TYPE, key(subject, 0)).orElseThrow());
        assertEquals(TaskStatus.FAILED, failed.status());
        var receipt = new PaymentRecoveryRetryReceipt(
                id("receipt"),
                request,
                "a".repeat(64),
                "admin",
                "test-operator",
                "b".repeat(64),
                "COLLECTION",
                subject,
                0L,
                id("order"),
                failed.id(),
                failed.attempts(),
                failed.nextExecuteAt(),
                "Injected rollback proof",
                "RETRIED",
                AT);
        assertThrows(
                IllegalStateException.class,
                () -> transactions.writeLocal(() -> {
                    tasks.retryFailed(failed.id(), "test-operator", "Injected rollback proof");
                    receipts.insert(receipt);
                    throw new IllegalStateException("Injected after actual audit insert");
                }));
        transactions.readSnapshot(() -> {
            var unchanged = tasks.find(AUDIT_TYPE, key(subject, 0)).orElseThrow();
            assertEquals(TaskStatus.FAILED, unchanged.status());
            assertEquals(failed.attempts(), unchanged.attempts());
            assertTrue(receipts.find(receipt.callerScopeHash(), request).isEmpty());
            return true;
        });
        transactions.writeLocal(() -> {
            tasks.retryFailed(failed.id(), "test-operator", "Injected rollback proof");
            receipts.insert(receipt);
            return true;
        });
        transactions.readSnapshot(() -> {
            assertEquals(
                    TaskStatus.PENDING,
                    tasks.find(AUDIT_TYPE, key(subject, 0)).orElseThrow().status());
            assertEquals(
                    receipt, receipts.find(receipt.callerScopeHash(), request).orElseThrow());
            return true;
        });
    }

    private void seed(String tenant, String payment) {
        transactions.writeLocal(() -> {
            cursors.insert(PaymentRecoveryCursor.init(payment, AT));
            tasks.submit(TaskSubmission.scheduled(PaymentRecoveryService.TYPE, key(payment, 0), AT));
            return true;
        });
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = PersistenceExceptionTranslationAutoConfiguration.class)
    @ComponentScan(basePackageClasses = PaymentRecoveryStorageConverter.class)
    @Import({
        PaymentRecoveryGatewayImpl.class,
        PaymentRecoveryRetryGatewayImpl.class,
        PaymentAcceptanceTransactions.class
    })
    static class Application {
        @Bean("delayedTaskClock")
        Clock delayedTaskClock() {
            return Clock.fixed(AT.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        }

        @Bean
        TaskHandler syntheticFailure() {
            return new TaskHandler() {
                @Override
                public String taskType() {
                    return AUDIT_TYPE;
                }

                @Override
                public void handle(TaskExecution task) {
                    throw new IllegalStateException("Injected native failure");
                }
            };
        }
    }
}
