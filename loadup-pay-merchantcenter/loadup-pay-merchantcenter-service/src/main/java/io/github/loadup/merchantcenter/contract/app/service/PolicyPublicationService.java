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

import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.CONTRACT_NOT_ADMITTING;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.INVALID_STATE;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.NOT_FOUND;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.POLICY_PUBLICATION_CONFLICT;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.REPLAY_NOT_ALLOWED;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.UNSUPPORTED_POLICY;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.TransactionGuard;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivationDTO;
import io.github.loadup.contracts.commercial.policy.CommercialPolicyParser;
import io.github.loadup.merchantcenter.client.contract.command.LimitPolicyPublishCommand;
import io.github.loadup.merchantcenter.client.contract.command.LimitPolicyReplayCommand;
import io.github.loadup.merchantcenter.client.contract.dto.LimitPolicyPublicationDTO;
import io.github.loadup.merchantcenter.client.contract.facade.LimitPolicyPublicationFacade;
import io.github.loadup.merchantcenter.contract.app.converter.PolicyPublicationConverter;
import io.github.loadup.merchantcenter.contract.app.model.PolicyActivationDispatch;
import io.github.loadup.merchantcenter.contract.app.port.CurrentContractGateway;
import io.github.loadup.merchantcenter.contract.app.port.PolicyActivationClient;
import io.github.loadup.merchantcenter.contract.app.port.PolicyPublicationCodec;
import io.github.loadup.merchantcenter.contract.app.security.PublicationActor;
import io.github.loadup.merchantcenter.contract.app.security.PublicationActorProvider;
import io.github.loadup.merchantcenter.contract.domain.gateway.PolicyPublicationGateway;
import io.github.loadup.merchantcenter.contract.domain.model.ContractStatus;
import io.github.loadup.merchantcenter.contract.domain.model.PolicyPublication;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Implements limit policy publication and activation. */
@Service
public class PolicyPublicationService implements LimitPolicyPublicationFacade {
    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);
    private final CommercialPolicyParser policies = new CommercialPolicyParser();
    private final PublicationActorProvider actors;
    private final Validator validator;
    private final PublicationTransactions transactions;
    private final CurrentContractGateway contracts;
    private final PolicyPublicationGateway publications;
    private final LimitPolicyCompiler compiler;
    private final PolicyPublicationCodec codec;
    private final PolicyActivationClient client;
    private final TaskTemplate outbox;
    private final PolicyPublicationConverter converter;
    private final IdGenerator ids;
    private final Clock clock;

    public PolicyPublicationService(
            PublicationActorProvider actors,
            Validator validator,
            PublicationTransactions transactions,
            CurrentContractGateway contracts,
            PolicyPublicationGateway publications,
            LimitPolicyCompiler compiler,
            PolicyPublicationCodec codec,
            PolicyActivationClient client,
            TaskTemplate outbox,
            PolicyPublicationConverter converter,
            IdGenerator ids,
            Clock clock) {
        this.actors = actors;
        this.validator = validator;
        this.transactions = transactions;
        this.contracts = contracts;
        this.publications = publications;
        this.compiler = compiler;
        this.codec = codec;
        this.client = client;
        this.outbox = outbox;
        this.converter = converter;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public LimitPolicyPublicationDTO publish(LimitPolicyPublishCommand command) {
        var actor = authorize(command, "pay:product:publish");
        var stored = transactions.writeLocal(() -> {
            DomainChecks.id(command.payeeMerchantId());
            DomainChecks.text(command.productId(), 64);
            DomainChecks.id(command.expectedContractId());
            DomainChecks.text(command.expectedSnapshotHash(), 128);
            var prior = publications.findByContract(command.expectedContractId(), command.expectedRevision());
            if (prior.isPresent()) {
                return replayOriginal(prior.get(), command);
            }
            var header = contracts
                    .lockByProduct(command.payeeMerchantId(), command.productId())
                    .orElseThrow(() -> new CommonException(NOT_FOUND));
            if (!header.merchantId().equals(command.payeeMerchantId())
                    || !header.productId().equals(command.productId())
                    || !header.id().equals(command.expectedContractId())) {
                throw new CommonException(IDEMPOTENCY_CONFLICT);
            }
            // A contender must see the winner after waiting on the shared signed-contract row.
            prior = publications.findByContract(header.id(), command.expectedRevision());
            if (prior.isPresent()) {
                return replayOriginal(prior.get(), command);
            }
            if (header.status() != ContractStatus.NORMAL) {
                throw new CommonException(CONTRACT_NOT_ADMITTING);
            }
            var snapshot = command.expectedRevision() == header.activeRevision()
                    ? contracts.snapshot(header)
                    : contracts.snapshot(header, command.expectedRevision());
            if (snapshot.revision() != command.expectedRevision()
                    || !snapshot.snapshotHash().equals(command.expectedSnapshotHash())) {
                throw new CommonException(IDEMPOTENCY_CONFLICT);
            }
            if (snapshot.effectiveTo() != null && !clock.instant().isBefore(snapshot.effectiveTo())) {
                throw new CommonException(CONTRACT_NOT_ADMITTING);
            }
            var selected = snapshot.items().values().stream()
                    .filter(item -> item.configuration().values().containsKey("trade.amountModel"))
                    .toList();
            if (selected.size() != 1) {
                throw new CommonException(UNSUPPORTED_POLICY);
            }
            var owner = publications.findByMerchant(command.payeeMerchantId());
            var policy = LimitPolicyCompiler.forMerchant(
                    command.payeeMerchantId(),
                    policies.parse(selected.getFirst().configuration()),
                    owner.map(PolicyPublication::policyId).orElse(null));
            var activation = compiler.compile(command.payeeMerchantId(), policy.limits());
            if (owner.isPresent()) {
                var source = owner.get();
                if (!"ACTIVE".equals(source.state())
                        || !source.policyId().equals(activation.policyId())
                        || source.policyVersion() != activation.policyVersion()
                        || !source.policyHash().equals(activation.policyHash())) {
                    throw new CommonException(POLICY_PUBLICATION_CONFLICT);
                }
                codec.decode(source);
                // Only the original publication owns a Task. Reuse cannot reset balances or dispatch another
                // activation.
                var reused = new PolicyPublication(
                        ids.generate(),
                        header.id(),
                        snapshot.revision(),
                        snapshot.snapshotHash(),
                        command.payeeMerchantId(),
                        command.productId(),
                        source.policyId(),
                        source.policyVersion(),
                        source.policyHash(),
                        source.activationPayload(),
                        "ACTIVE",
                        null,
                        LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS),
                        source.activatedAt(),
                        1,
                        0);
                publications.insert(reused);
                return reused;
            }
            if (publications.findByPolicy(activation.policyId()).isPresent()) {
                throw new CommonException(POLICY_PUBLICATION_CONFLICT);
            }
            var now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
            var initial = new PolicyPublication(
                    ids.generate(),
                    header.id(),
                    snapshot.revision(),
                    snapshot.snapshotHash(),
                    command.payeeMerchantId(),
                    command.productId(),
                    activation.policyId(),
                    activation.policyVersion(),
                    activation.policyHash(),
                    codec.encode(activation),
                    "INIT",
                    null,
                    now,
                    null,
                    1,
                    0);
            publications.insert(initial);
            String event = outbox.submit(TaskSubmission.immediate(
                    PolicyActivationDispatch.TYPE,
                    initial.id(),
                    JsonUtil.toJson(new PolicyActivationDispatch(initial.id()))));
            var publishing = initial.publishing(event);
            publications.update(publishing, initial.rowVersion());
            return publishing;
        });
        return transactions.guarded(() -> present(stored));
    }

    private PolicyPublication replayOriginal(PolicyPublication stored, LimitPolicyPublishCommand command) {
        stored.requireSource(
                command.expectedContractId(),
                command.expectedRevision(),
                command.expectedSnapshotHash(),
                command.payeeMerchantId(),
                command.productId());
        codec.decode(stored);
        return stored;
    }

    @Override
    public LimitPolicyPublicationDTO detail(IdQuery query) {
        var actor = authorize(query, "pay:product:publication:read");
        return transactions.guarded(() -> {
            DomainChecks.id(query.id());
            var stored = publications.findById(query.id()).orElseThrow(() -> new CommonException(NOT_FOUND));
            codec.decode(stored);
            return present(stored);
        });
    }

    @Override
    public LimitPolicyPublicationDTO replay(LimitPolicyReplayCommand command) {
        var actor = authorize(command, "pay:product:publication:replay");
        TransactionGuard.requireAbsent(INVALID_STATE);
        return transactions.guarded(() -> {
            DomainChecks.id(command.publicationId());
            DomainChecks.text(command.reason(), 512);
            var stored =
                    publications.findById(command.publicationId()).orElseThrow(() -> new CommonException(NOT_FOUND));
            codec.decode(stored);
            var queue = queue(stored).orElseThrow(() -> new CommonException(REPLAY_NOT_ALLOWED));
            if (queue.status() != TaskStatus.FAILED) {
                throw new CommonException(REPLAY_NOT_ALLOWED);
            }
            try {
                outbox.retryFailed(stored.outboxEventId(), actor.principalId(), command.reason());
            } catch (CommonException failure) {
                if (failure.getResultCode() == io.github.loadup.components.task.TaskResultCodeEnum.INVALID_STATE) {
                    throw new CommonException(REPLAY_NOT_ALLOWED);
                }
                throw failure;
            }
            return present(publications.findById(stored.id()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID)));
        });
    }

    /**
     * Trusted Outbox handler entry point; no user authentication is reconstructed from queued data.
     */
    public void deliver(TaskExecution event, String publicationId) {
        TransactionGuard.requireAbsent(INVALID_STATE);
        if (event == null || !PolicyActivationDispatch.TYPE.equals(event.taskType())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var stored = transactions.guarded(
                () -> publications.findById(publicationId).orElseThrow(() -> new CommonException(NOT_FOUND)));
        if (!publicationId.equals(stored.id())
                || !Objects.equals(event.id(), stored.outboxEventId())
                || !Objects.equals(event.bizId(), publicationId)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var command = codec.decode(stored);
        if ("ACTIVE".equals(stored.state())) {
            return;
        }
        var ack = client.activate(command, leaseBudget(event)); // Network I/O is outside every local transaction.
        validateAck(stored, ack);
        LocalDateTime activatedAt = BusinessTime.local(ack.activatedAt());
        transactions.writeLocal(() -> {
            var current = publications.lockById(publicationId).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            current.requireSameIntent(stored);
            var active = current.acknowledge(stored.outboxEventId(), activatedAt);
            if (active != current) {
                publications.update(active, current.rowVersion());
            }
            return active;
        });
    }

    private Duration leaseBudget(TaskExecution event) {
        if (event.leaseUntil() == null) {
            throw new CommonException(INVALID_STATE);
        }
        return TaskExecution.requireLeaseBudget(
                now(), event.leaseUntil(), LEASE_COMMIT_RESERVE, DEPENDENCY_UNAVAILABLE);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }

    private void validateAck(PolicyPublication stored, LimitPolicyActivationDTO ack) {
        if (ack == null
                || !stored.policyId().equals(ack.policyId())
                || stored.policyVersion() != ack.policyVersion()
                || !stored.policyHash().equals(ack.policyHash())
                || ack.activatedAt() == null
                || ack.activatedAt().getNano() % 1000 != 0
                || ack.activatedAt().getYear() < 1970
                || ack.activatedAt().getYear() >= 9999) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
    }

    private LimitPolicyPublicationDTO present(PolicyPublication stored) {
        if ("ACTIVE".equals(stored.state()) && stored.outboxEventId() == null) {
            return converter.toDTO(stored, "REUSED", null);
        }
        var queue = queue(stored);
        if (queue.isPresent()) {
            var task = queue.get();
            return converter.toDTO(stored, task.status().name(), task.attempts());
        }
        // The worker commits the business ACK before deleting the task. Refresh a possibly older
        // business read.
        var latest = publications.findById(stored.id()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        latest.requireSameIntent(stored);
        if (!"ACTIVE".equals(latest.state())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return converter.toDTO(latest, TaskStatus.SUCCEEDED.name(), null);
    }

    private Optional<TaskExecution> queue(PolicyPublication stored) {
        if (stored.outboxEventId() == null) return Optional.empty();
        return outbox.find(stored.outboxEventId()).map(task -> {
            if (!stored.id().equals(task.bizId())
                    || !stored.outboxEventId().equals(task.id())
                    || !PolicyActivationDispatch.TYPE.equals(task.taskType())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return task;
        });
    }

    private PublicationActor authorize(Object command, String permission) {
        if (command == null || !validator.validate(command).isEmpty()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var actor = actors.current();
        if (!actor.permissions().contains(permission)) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        return actor;
    }
}
