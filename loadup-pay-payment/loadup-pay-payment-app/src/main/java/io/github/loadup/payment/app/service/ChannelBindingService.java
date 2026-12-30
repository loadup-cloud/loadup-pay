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

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.TransactionGuard;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.payment.app.converter.ChannelBindingConverter;
import io.github.loadup.payment.app.port.ChannelBindingCodec;
import io.github.loadup.payment.app.security.PaymentActor;
import io.github.loadup.payment.app.security.PaymentActorProvider;
import io.github.loadup.payment.client.command.ChannelBindingPublishCommand;
import io.github.loadup.payment.client.command.ChannelBindingRevokeCommand;
import io.github.loadup.payment.client.command.ChannelBindingSuspendCommand;
import io.github.loadup.payment.client.dto.ChannelBindingChangeDTO;
import io.github.loadup.payment.client.dto.ChannelBindingDTO;
import io.github.loadup.payment.client.enums.ChannelBindingState;
import io.github.loadup.payment.client.facade.ChannelBindingFacade;
import io.github.loadup.payment.client.query.ChannelBindingDetailQuery;
import io.github.loadup.payment.client.query.MerchantRoutingQuery;
import io.github.loadup.payment.domain.gateway.ChannelBindingManagementGateway;
import io.github.loadup.payment.domain.model.ChannelBindingChangeReceipt;
import io.github.loadup.payment.domain.model.ChannelMerchantBinding;
import io.github.loadup.payment.domain.model.StoredChannelBindingRevision;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Application service managing channel bindings and their revisions. */
@Service
public class ChannelBindingService implements ChannelBindingFacade {
    private final PaymentActorProvider actors;
    private final ChannelBindingManagementGateway store;
    private final ChannelBindingConverter converter;
    private final ChannelBindingCodec codec;
    private final PaymentAcceptanceTransactions transactions;
    private final IdGenerator ids;
    private final Validator validator;
    private final Clock clock;
    private final String managementService;

    public ChannelBindingService(
            PaymentActorProvider actors,
            ChannelBindingManagementGateway store,
            ChannelBindingConverter converter,
            ChannelBindingCodec codec,
            PaymentAcceptanceTransactions transactions,
            IdGenerator ids,
            Validator validator,
            Clock clock,
            @Value("${loadup.modules.payment.channel-management-service-id:pay-ops}") String managementService) {
        this.actors = actors;
        this.store = store;
        this.converter = converter;
        this.codec = codec;
        this.transactions = transactions;
        this.ids = ids;
        this.validator = validator;
        this.clock = clock;
        this.managementService = DomainChecks.id(managementService);
    }

    @Override
    public ChannelBindingChangeDTO publish(ChannelBindingPublishCommand command) {
        validate(command);
        var actor = actor("pay:payment:binding:publish");
        return transactions.guarded(() -> {
            DomainChecks.id(command.payeeMerchantId());
            DomainChecks.id(command.bindingCode());
            DomainChecks.text(command.requestKey(), 128);
            // The typed identity validates channel and mode; executable capabilities belong to
            // registered providers.
            var candidate = converter.toBinding(
                    command,
                    "candidate",
                    codec.accountScopeHash(command.channel(), converter.toIdentity(command.identity())));
            String digest = codec.requestDigest(actor.serviceId(), "PUBLISH", command);
            return transactions.writeLocal(() -> {
                var prior = store.lock(command.payeeMerchantId(), command.bindingCode());
                if (prior.isPresent()) {
                    var receipt = store.receipt(prior.get().id(), command.requestKey());
                    if (receipt.isPresent()) {
                        return replay(actor, prior.get(), receipt.get(), "PUBLISH", digest);
                    }
                }
                var head = prior.orElseGet(() -> new ChannelMerchantBinding(
                        ids.generate(),
                        command.payeeMerchantId(),
                        command.bindingCode(),
                        command.channel(),
                        command.accessMode(),
                        ChannelBindingState.INIT,
                        null,
                        0,
                        0,
                        0));
                if (head.rowVersion() != command.expectedVersion()) {
                    throw new CommonException(CONCURRENT_UPDATE);
                }
                if (head.state() == ChannelBindingState.REVOKED) {
                    throw new CommonException(INVALID_STATE);
                }
                if (head.channel() != command.channel() || head.accessMode() != command.accessMode()) {
                    throw new CommonException(IDEMPOTENCY_CONFLICT);
                }
                if (prior.isPresent()) {
                    requireRevision(head);
                }
                String revisionId = ids.generate();
                var binding = converter.toBinding(command, revisionId, candidate.accountScopeHash());
                int ordinal = Math.incrementExact(head.currentRevision());
                var publishedAt = now();
                String payload = codec.encodeIdentity(binding.identity());
                var revision = converter.toStored(
                        binding, head.id(), ordinal, codec.checksum(payload), actor.serviceId(), publishedAt);
                var updated = head.publish(binding, ordinal, command.priority());
                store.insertRevision(revision);
                if (prior.isPresent()) {
                    store.updateHead(updated, head.rowVersion());
                } else {
                    store.insertHead(updated);
                }
                var receipt = receipt(actor, updated, "PUBLISH", command.requestKey(), digest, publishedAt);
                store.insertReceipt(receipt);
                return converter.toChange(receipt);
            });
        });
    }

    @Override
    public ChannelBindingChangeDTO suspend(ChannelBindingSuspendCommand command) {
        validate(command);
        return changeState(
                actor("pay:payment:binding:suspend"),
                command.payeeMerchantId(),
                command.bindingCode(),
                command.requestKey(),
                command.expectedVersion(),
                "SUSPEND",
                command);
    }

    @Override
    public ChannelBindingChangeDTO revoke(ChannelBindingRevokeCommand command) {
        validate(command);
        return changeState(
                actor("pay:payment:binding:revoke"),
                command.payeeMerchantId(),
                command.bindingCode(),
                command.requestKey(),
                command.expectedVersion(),
                "REVOKE",
                command);
    }

    private ChannelBindingChangeDTO changeState(
            PaymentActor actor,
            String payee,
            String bindingCode,
            String key,
            long expectedVersion,
            String kind,
            Object command) {
        return transactions.guarded(() -> {
            DomainChecks.id(payee);
            DomainChecks.id(bindingCode);
            DomainChecks.text(key, 128);
            String digest = codec.requestDigest(actor.serviceId(), kind, command);
            return transactions.writeLocal(() -> {
                var head = store.lock(payee, bindingCode).orElseThrow(() -> new CommonException(NOT_FOUND));
                var prior = store.receipt(head.id(), key);
                if (prior.isPresent()) {
                    return replay(actor, head, prior.get(), kind, digest);
                }
                if (head.rowVersion() != expectedVersion) {
                    throw new CommonException(CONCURRENT_UPDATE);
                }
                if (head.state() == ChannelBindingState.REVOKED && "SUSPEND".equals(kind)) {
                    throw new CommonException(INVALID_STATE);
                }
                requireRevision(head);
                var updated = "REVOKE".equals(kind) ? head.revoke() : head.suspend();
                store.updateHead(updated, head.rowVersion());
                var receipt = receipt(actor, updated, kind, key, digest, now());
                store.insertReceipt(receipt);
                return converter.toChange(receipt);
            });
        });
    }

    @Override
    public ChannelBindingDTO detail(ChannelBindingDetailQuery query) {
        validate(query);
        var actor = actor("pay:payment:binding:read");
        return transactions.guarded(() -> {
            DomainChecks.id(query.payeeMerchantId());
            DomainChecks.id(query.bindingCode());
            var head = store.find(query.payeeMerchantId(), query.bindingCode())
                    .orElseThrow(() -> new CommonException(NOT_FOUND));
            return converter.toDTO(head, requireRevision(head));
        });
    }

    private StoredChannelBindingRevision requireRevision(ChannelMerchantBinding head) {
        var revision =
                store.revision(head.currentRevisionId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        if (!head.id().equals(revision.bindingId())
                || head.currentRevision() != revision.revision()
                || !head.payeeMerchantId().equals(revision.binding().payeeMerchantId())
                || head.channel() != revision.binding().channel()
                || head.accessMode() != revision.binding().accessMode()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return revision;
    }

    private ChannelBindingChangeDTO replay(
            PaymentActor actor,
            ChannelMerchantBinding head,
            ChannelBindingChangeReceipt receipt,
            String kind,
            String digest) {
        if (!receipt.callerServiceId().equals(actor.serviceId())) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        if (!receipt.kind().equals(kind) || !receipt.requestDigest().equals(digest)) {
            throw new CommonException(IDEMPOTENCY_CONFLICT);
        }
        if (!head.id().equals(receipt.bindingId())
                || head.rowVersion() < receipt.appliedVersion()
                || head.currentRevision() < receipt.revision()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        requireRevision(head);
        var original =
                store.revision(receipt.bindingRevisionId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        if (!head.id().equals(original.bindingId())
                || original.revision() != receipt.revision()
                || !head.payeeMerchantId().equals(original.binding().payeeMerchantId())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return converter.toChange(receipt);
    }

    private ChannelBindingChangeReceipt receipt(
            PaymentActor actor, ChannelMerchantBinding head, String kind, String key, String digest, LocalDateTime at) {
        return new ChannelBindingChangeReceipt(
                ids.generate(),
                head.id(),
                kind,
                key,
                digest,
                actor.serviceId(),
                head.currentRevisionId(),
                head.currentRevision(),
                head.state(),
                head.rowVersion(),
                at);
    }

    private PaymentActor actor(String permission) {
        var actor = actors.current();
        if (!actor.allowsChannelManagement(managementService, permission)) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        TransactionGuard.requireAbsent(INVALID_STATE);
        return actor;
    }

    private void validate(Object value) {
        if (value == null || !validator.validate(value).isEmpty()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }

    @Override
    public List<ChannelBindingDTO> accounts(MerchantRoutingQuery query) {
        validate(query);
        actor("pay:payment:binding:read");
        String after = query.after() == null ? "" : query.after();
        return transactions.guarded(() -> store.summaries(DomainChecks.id(query.payeeMerchantId()), after).stream()
                .map(summary -> {
                    var head = summary.head();
                    return new ChannelBindingDTO(
                            head.id(),
                            head.payeeMerchantId(),
                            head.bindingCode(),
                            head.channel(),
                            head.accessMode(),
                            head.state(),
                            head.currentRevisionId(),
                            head.currentRevision(),
                            summary.methods(),
                            head.priority(),
                            head.rowVersion());
                })
                .toList());
    }
}
