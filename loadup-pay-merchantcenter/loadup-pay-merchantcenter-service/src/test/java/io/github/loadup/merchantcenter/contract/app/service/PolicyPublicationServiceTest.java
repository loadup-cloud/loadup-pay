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
package io.github.loadup.merchantcenter.contract.app.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.commercial.error.ProductResultCodeEnum;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivateCommand;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivationDTO;
import io.github.loadup.contracts.commercial.plan.Condition;
import io.github.loadup.contracts.commercial.plan.ConfigurationLayer;
import io.github.loadup.contracts.commercial.plan.TypedValue;
import io.github.loadup.contracts.commercial.plan.ValueOrigin;
import io.github.loadup.merchantcenter.client.contract.command.LimitPolicyPublishCommand;
import io.github.loadup.merchantcenter.client.contract.command.LimitPolicyReplayCommand;
import io.github.loadup.merchantcenter.contract.app.converter.PolicyPublicationConverter;
import io.github.loadup.merchantcenter.contract.app.converter.PolicyPublicationConverterImpl;
import io.github.loadup.merchantcenter.contract.app.model.PolicyActivationDispatch;
import io.github.loadup.merchantcenter.contract.app.port.CurrentContractGateway;
import io.github.loadup.merchantcenter.contract.app.port.PolicyActivationClient;
import io.github.loadup.merchantcenter.contract.app.port.PolicyPublicationCodec;
import io.github.loadup.merchantcenter.contract.app.security.PublicationActor;
import io.github.loadup.merchantcenter.contract.domain.gateway.PolicyPublicationGateway;
import io.github.loadup.merchantcenter.contract.domain.model.ContractRecord;
import io.github.loadup.merchantcenter.contract.domain.model.ContractStatus;
import io.github.loadup.merchantcenter.contract.domain.model.MerchantContractRevision;
import io.github.loadup.merchantcenter.contract.domain.model.PolicyPublication;
import io.github.loadup.merchantcenter.contract.domain.model.ResolvedContractItem;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PolicyPublicationServiceTest {
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PolicyPublicationConverterImpl.class);
    final CurrentContractGateway contracts = mock(CurrentContractGateway.class);
    final PolicyPublicationGateway publications = mock(PolicyPublicationGateway.class);
    final PolicyPublicationCodec codec = mock(PolicyPublicationCodec.class);
    final PolicyActivationClient client = mock(PolicyActivationClient.class);
    final TaskTemplate outbox = mock(TaskTemplate.class);
    final UnitTransactions manager = new UnitTransactions();
    final LocalDateTime now = LocalDateTime.of(2026, 10, 21, 10, 0);
    final Clock clock = Clock.fixed(now.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone());
    final LimitPolicyCompiler compiler = new LimitPolicyCompiler();
    final PublicationActor actor = new PublicationActor(
            "operator",
            Set.of("pay:product:publish", "pay:product:publication:read", "pay:product:publication:replay"));
    final PolicyPublicationService service = new PolicyPublicationService(
            () -> actor,
            validation.getValidator(),
            new PublicationTransactions(manager),
            contracts,
            publications,
            compiler,
            codec,
            client,
            outbox,
            context.getBean(PolicyPublicationConverter.class),
            (IdGenerator) () -> "publication",
            clock);
    final MerchantContractRevision snapshot;
    final LimitPolicyActivateCommand activation;

    PolicyPublicationServiceTest() {
        var item = new ResolvedContractItem(
                "acquiring",
                1,
                "ACQUIRE",
                AcquiringFixtures.configuration(AcquiringFixtures.values()),
                Condition.always(),
                new ValueOrigin(ConfigurationLayer.PRODUCT, "bundle", 1));
        snapshot = new MerchantContractRevision(
                "merchant",
                "scope",
                "contract",
                1,
                "plan",
                1,
                clock.instant().minusSeconds(3600),
                clock.instant().minusSeconds(3600),
                null,
                Map.of("acquiring", item));
        activation = compiler.compile(
                "merchant", AcquiringFixtures.validated(item.configuration()).limits());
        when(codec.encode(any())).thenReturn("frozen-activation");
        when(codec.decode(any())).thenReturn(activation);
        when(outbox.submit(any())).thenReturn("event");
        queue("PENDING");
        when(contracts.lockByProduct("merchant", "scope"))
                .thenReturn(Optional.of(new ContractRecord(
                        "contract",
                        "merchant",
                        "scope",
                        "plan",
                        ContractStatus.NORMAL,
                        1,
                        1,
                        "sign",
                        "digest",
                        "admin",
                        now,
                        now)));
        when(contracts.snapshot(any())).thenReturn(snapshot);
    }

    @AfterEach
    void close() {
        context.close();
        validation.close();
    }

    LimitPolicyPublishCommand command() {
        return new LimitPolicyPublishCommand("merchant", "scope", "contract", 1, snapshot.snapshotHash());
    }

    PolicyPublication pending() {
        return new PolicyPublication(
                        "publication",
                        "contract",
                        1,
                        snapshot.snapshotHash(),
                        "merchant",
                        "scope",
                        "policy",
                        1,
                        activation.policyHash(),
                        "frozen-activation",
                        "INIT",
                        null,
                        now,
                        null,
                        1,
                        0)
                .publishing("event");
    }

    void queue(String status) {
        when(outbox.find("event"))
                .thenReturn(Optional.of(new TaskExecution(
                        "event",
                        PolicyActivationDispatch.TYPE,
                        "publication",
                        null,
                        TaskStatus.valueOf(status),
                        1,
                        0,
                        now.plusSeconds(30),
                        null)));
    }

    TaskExecution deliveryEvent(String eventId) {
        return deliveryEvent(eventId, now.plusSeconds(10));
    }

    TaskExecution deliveryEvent(String eventId, LocalDateTime leaseUntil) {
        return new TaskExecution(
                eventId,
                PolicyActivationDispatch.TYPE,
                "publication",
                null,
                TaskStatus.RUNNING,
                1,
                5,
                leaseUntil,
                null);
    }

    LimitPolicyActivationDTO ack() {
        return new LimitPolicyActivationDTO(
                "policy",
                1,
                activation.policyHash(),
                now.atZone(BusinessTime.zone()).toOffsetDateTime());
    }

    @Test
    void publicationAndOutboxEnqueueShareOneTransactionWithoutRemoteIo() {
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    return null;
                })
                .when(publications)
                .insert(any());
        when(outbox.submit(any())).thenAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return "event";
        });
        assertEquals("PUBLISHING", service.publish(command()).state());
        verify(client, never()).activate(any(), any());
        assertEquals(1, manager.commits);
    }

    @Test
    void originalPublicationReplaysWithoutCurrentContractRevalidationOrNewEvent() {
        when(publications.findByContract("contract", 1)).thenReturn(Optional.of(pending()));
        assertEquals("event", service.publish(command()).outboxEventId());
        verifyNoInteractions(contracts);
        verify(outbox, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    @Test
    void queueInsertFailureRollsBackThePublicationIntent() {
        when(outbox.submit(any())).thenThrow(new CommonException(ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE));
        assertThrows(CommonException.class, () -> service.publish(command()));
        assertEquals(1, manager.rollbacks);
        assertEquals(0, manager.commits);
    }

    @Test
    void theRemoteActivationCallRunsOutsideTheAckTransaction() {
        when(publications.findById("publication")).thenReturn(Optional.of(pending()));
        when(publications.lockById("publication")).thenReturn(Optional.of(pending()));
        when(client.activate(any(), any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return ack();
        });
        service.deliver(deliveryEvent("event"), "publication");
        verify(publications)
                .update(
                        argThat(value -> "ACTIVE".equals(value.state())
                                && value.activatedAt().equals(now)),
                        eq(1L));
    }

    @Test
    void activationUsesRemainingTaskLeaseLessLocalCommitReserve() {
        when(publications.findById("publication")).thenReturn(Optional.of(pending()));
        when(publications.lockById("publication")).thenReturn(Optional.of(pending()));
        when(client.activate(any(), any())).thenReturn(ack());
        service.deliver(deliveryEvent("event"), "publication");
        verify(client).activate(eq(activation), eq(Duration.ofMillis(9_750)));
    }

    @Test
    void insufficientLeaseSkipsActivationAndLetsTaskRetry() {
        when(publications.findById("publication")).thenReturn(Optional.of(pending()));
        var failure = assertThrows(
                CommonException.class,
                () -> service.deliver(deliveryEvent("event", now.plusNanos(250_000_000L)), "publication"));
        assertEquals(ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE, failure.getResultCode());
        verify(client, never()).activate(any(), any());
        verify(publications, never()).lockById(anyString());
    }

    @Test
    void missingLeaseCannotAuthorizeActivation() {
        when(publications.findById("publication")).thenReturn(Optional.of(pending()));
        var failure =
                assertThrows(CommonException.class, () -> service.deliver(deliveryEvent("event", null), "publication"));
        assertEquals(ProductResultCodeEnum.INVALID_STATE, failure.getResultCode());
        verify(client, never()).activate(any(), any());
        verify(publications, never()).lockById(anyString());
    }

    @Test
    void wrongHashAckDoesNotActivateTheLocalContractReceipt() {
        when(publications.findById("publication")).thenReturn(Optional.of(pending()));
        when(client.activate(any(), any()))
                .thenReturn(new LimitPolicyActivationDTO("policy", 1, "f".repeat(64), ack().activatedAt()));
        assertThrows(CommonException.class, () -> service.deliver(deliveryEvent("event"), "publication"));
        verify(publications, never()).lockById(anyString());
    }

    @Test
    void remoteSuccessBeforeALocalFailureIsSafeToRetryWithTheSamePolicy() {
        when(publications.findById("publication")).thenReturn(Optional.of(pending()));
        when(publications.lockById("publication")).thenReturn(Optional.of(pending()));
        when(client.activate(any(), any())).thenReturn(ack());
        doThrow(new CommonException(ProductResultCodeEnum.POLICY_PUBLICATION_CONFLICT))
                .doNothing()
                .when(publications)
                .update(any(), eq(1L));
        assertThrows(CommonException.class, () -> service.deliver(deliveryEvent("event"), "publication"));
        service.deliver(deliveryEvent("event"), "publication");
        verify(client, times(2)).activate(eq(activation), eq(Duration.ofMillis(9_750)));
    }

    @Test
    void anAlreadyActiveReceiptCompletesDuplicateDeliveryWithoutAnotherNetworkCall() {
        when(publications.findById("publication"))
                .thenReturn(Optional.of(pending().acknowledge("event", now)));
        service.deliver(deliveryEvent("event"), "publication");
        verify(client, never()).activate(any(), any());
    }

    @Test
    void aCrossWiredTaskExecutionCannotActivateThePublication() {
        when(publications.findById("publication")).thenReturn(Optional.of(pending()));
        assertThrows(CommonException.class, () -> service.deliver(deliveryEvent("other-event"), "publication"));
        verify(client, never()).activate(any(), any());
    }

    @Test
    void completionBetweenDetailReadsReloadsTheAckInsteadOfReportingCorruption() {
        when(publications.findById("publication"))
                .thenReturn(Optional.of(pending()), Optional.of(pending().acknowledge("event", now)));
        when(outbox.find("event")).thenReturn(Optional.empty());
        assertEquals("ACTIVE", service.detail(new IdQuery("publication")).state());
    }

    @Test
    void failedDeliveryReplayUsesTheOriginalEventAndAuditsTheOperator() {
        when(publications.findById("publication")).thenReturn(Optional.of(pending()));
        queue("FAILED");
        service.replay(new LimitPolicyReplayCommand("publication", "reviewed"));
        verify(outbox).retryFailed("event", "operator", "reviewed");
        verify(outbox, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
    }

    static final class UnitTransactions extends AbstractPlatformTransactionManager {
        int commits;
        int rollbacks;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {}

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commits++;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbacks++;
        }
    }

    @Test
    void fullPublicationRejectsInvalidNonLimitPolicyBeforePersistingOrEnqueuing() {
        for (boolean unknown : new boolean[] {false, true}) {
            var values = AcquiringFixtures.values();
            if (unknown) {
                values.put("order.allowReopen", TypedValue.bool(true));
            } else {
                values.remove("notify.timeoutMillis");
            }
            var item = new ResolvedContractItem(
                    "acquiring",
                    1,
                    "ACQUIRE",
                    AcquiringFixtures.configuration(values),
                    Condition.always(),
                    new ValueOrigin(ConfigurationLayer.PRODUCT, "bundle", 1));
            var invalid = new MerchantContractRevision(
                    "merchant",
                    "scope",
                    "contract",
                    1,
                    "plan",
                    1,
                    snapshot.signedAt(),
                    snapshot.effectiveFrom(),
                    null,
                    Map.of("acquiring", item));
            when(contracts.snapshot(any())).thenReturn(invalid);
            var command = new LimitPolicyPublishCommand("merchant", "scope", "contract", 1, invalid.snapshotHash());
            var failure = assertThrows(CommonException.class, () -> service.publish(command));
            assertEquals(ProductResultCodeEnum.UNSUPPORTED_POLICY, failure.getResultCode());
        }
        verify(publications, never()).insert(any());
        verify(outbox, never()).submit(ArgumentMatchers.any(TaskSubmission.class));
        verifyNoInteractions(client);
    }

    @Test
    void newRevisionReusesOriginalActivationWithoutSubmittingOrLookingUpAnotherTask() {
        var next = new MerchantContractRevision(
                snapshot.merchantId(),
                snapshot.productId(),
                snapshot.contractId(),
                2,
                snapshot.planCode(),
                snapshot.planVersion(),
                snapshot.signedAt(),
                snapshot.effectiveFrom(),
                null,
                snapshot.items());
        when(contracts.snapshot(any(), ArgumentMatchers.eq(2))).thenReturn(next);
        when(publications.findByMerchant("merchant"))
                .thenReturn(Optional.of(pending().acknowledge("event", now)));
        var result =
                service.publish(new LimitPolicyPublishCommand("merchant", "scope", "contract", 2, next.snapshotHash()));
        assertEquals("ACTIVE", result.state());
        assertEquals("REUSED", result.deliveryStatus());
        assertEquals(2, result.contractRevision());
        Assertions.assertNull(result.outboxEventId());
        verifyNoInteractions(outbox, client);
    }
}
