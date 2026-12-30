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

import io.github.loadup.commons.enums.CommonResultCodeEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.commercial.error.ContractResultCodeEnum;
import io.github.loadup.contracts.commercial.plan.ContractCodec;
import io.github.loadup.contracts.commercial.plan.ContractIdentity;
import io.github.loadup.contracts.commercial.plan.ContractValues;
import io.github.loadup.contracts.commercial.plan.PlanSource;
import io.github.loadup.contracts.commercial.plan.PlanSource.FrozenPlan;
import io.github.loadup.contracts.commercial.plan.TypedValue;
import io.github.loadup.contracts.commercial.policy.CommercialPolicyParser;
import io.github.loadup.merchantcenter.client.contract.command.ContractActivateCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractAppendCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractSignCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractStatusCommand;
import io.github.loadup.merchantcenter.client.contract.dto.CheckoutPreviewDTO;
import io.github.loadup.merchantcenter.client.contract.dto.MerchantContractDTO;
import io.github.loadup.merchantcenter.client.contract.facade.MerchantContractFacade;
import io.github.loadup.merchantcenter.client.contract.query.CheckoutPreviewQuery;
import io.github.loadup.merchantcenter.client.contract.query.ContractHistoryQuery;
import io.github.loadup.merchantcenter.client.contract.query.MerchantContractPageQuery;
import io.github.loadup.merchantcenter.contract.app.converter.ContractConverter;
import io.github.loadup.merchantcenter.contract.app.port.CollectionGateway;
import io.github.loadup.merchantcenter.contract.app.port.CurrentContractGateway;
import io.github.loadup.merchantcenter.contract.app.support.MerchantFacts;
import io.github.loadup.merchantcenter.contract.domain.gateway.MerchantContractGateway;
import io.github.loadup.merchantcenter.contract.domain.gateway.RequestKeyConflictException;
import io.github.loadup.merchantcenter.contract.domain.model.ContractRecord;
import io.github.loadup.merchantcenter.contract.domain.model.ContractRevisionRecord;
import io.github.loadup.merchantcenter.contract.domain.model.ContractSigner;
import io.github.loadup.merchantcenter.contract.domain.model.ContractStatus;
import io.github.loadup.merchantcenter.contract.domain.model.MerchantContractRevision;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Implements merchant contract creation, revision and lifecycle operations. */
@Service
public class MerchantContractService implements MerchantContractFacade {
    private final CurrentContractGateway current;
    private final PlanSource catalog;
    private final MerchantContractGateway gateway;
    private final ContractCodec codec;
    private final ContractConverter converter;
    private final MerchantFacts facts;
    private final CollectionGateway collections;
    private final Clock clock;
    private final IdGenerator ids;
    private final TransactionTemplate transactions;

    public MerchantContractService(
            CurrentContractGateway current,
            PlanSource catalog,
            MerchantContractGateway gateway,
            ContractCodec codec,
            ContractConverter converter,
            MerchantFacts facts,
            CollectionGateway collections,
            Clock clock,
            PlatformTransactionManager transactionManager,
            IdGenerator ids) {
        this.current = current;
        this.catalog = catalog;
        this.gateway = gateway;
        this.codec = codec;
        this.converter = converter;
        this.facts = facts;
        this.collections = collections;
        this.clock = clock;
        this.ids = ids;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public MerchantContractDTO preview(ContractSignCommand command, String actor) {
        validate(command, actor);
        var profile = facts.load(command.merchantId());
        var entry = catalog.fetch(command.planVersionId());
        requirePlan(entry);
        Instant now = clock.instant();
        String id = ids.generate();
        var snapshot = sign(id, 1, entry, command, profile, now);
        return converter.toContract(header(id, command, "preview", actor, now), snapshot);
    }

    public MerchantContractDTO sign(ContractSignCommand command, String actor) {
        validate(command, actor);
        String digest = requestDigest(command);
        var existing = gateway.findByRequest(command.requestKey());
        if (existing.isPresent()) {
            return replay(existing.get(), digest);
        }
        var entry = catalog.fetch(command.planVersionId());
        try {
            return Objects.requireNonNull(transactions.execute(status -> {
                var profile = facts.load(command.merchantId());
                // Recheck after the lock; a competing signer may have committed while we waited.
                var replay = gateway.findByRequest(command.requestKey());
                if (replay.isPresent()) {
                    return replay(replay.get(), digest);
                }
                requirePlan(entry);
                Instant now = clock.instant();
                String id = ids.generate();
                var snapshot = sign(id, 1, entry, command, profile, now);
                var header = header(id, command, digest, actor, now);
                var revision = new ContractRevisionRecord(
                        ids.generate(),
                        id,
                        1,
                        command.planVersionId(),
                        command.requestKey(),
                        digest,
                        actor,
                        codec.write(snapshot),
                        snapshot.snapshotHash(),
                        header.createdAt(),
                        header.createdAt());
                gateway.insert(header, revision);
                return converter.toContract(header, snapshot);
            }));
        } catch (RequestKeyConflictException e) {
            // Roll back both inserts before reading the winner in a fresh session.
            var winner = gateway.findByRequest(command.requestKey());
            if (winner.isPresent()) {
                return replay(winner.get(), digest);
            }
            throw new CommonException(ContractResultCodeEnum.CONFLICT, e);
        }
    }

    private void validate(ContractSignCommand command, String actor) {
        ContractIdentity.actor(actor);
        ContractIdentity.code(command.merchantId(), 64);
        ContractIdentity.code(command.productId(), 64);
        ContractIdentity.code(command.requestKey(), 128);
        if (command.values() == null) {
            throw new CommonException(ContractResultCodeEnum.SELECTION_AND_VALUES_REQUIRED);
        }
    }

    private void requirePlan(FrozenPlan entry) {
        if (!clock.instant().isBefore(entry.expiresAt())) {
            throw new CommonException(ContractResultCodeEnum.PLAN_MUST_BE_PUBLISHED_AND_ON_SALE);
        }
    }

    private MerchantContractRevision sign(
            String id,
            int version,
            FrozenPlan entry,
            ContractSignCommand command,
            Map<String, TypedValue> profile,
            Instant now) {
        var plan = entry.plan();
        var snapshot = new ContractSigner()
                .sign(
                        command.merchantId(),
                        command.productId(),
                        id,
                        version,
                        plan,
                        plan.defaultSelection(),
                        Map.of(
                                "product",
                                ContractValues.typedValues(
                                        plan.items().get("product").product(), command.values())),
                        profile,
                        now,
                        command.effectiveFrom() == null ? now : command.effectiveFrom(),
                        command.effectiveTo());
        var items = snapshot.items().values();
        var acquiring = items.stream()
                .filter(item -> item.configuration().values().containsKey("trade.amountModel"))
                .toList();
        if (!command.productId().equals(entry.productId())) {
            throw new CommonException(ContractResultCodeEnum.CONTRACT_IDENTITY_MISMATCH);
        }
        if (!acquiring.isEmpty()) {
            new CommercialPolicyParser().parse(acquiring.getFirst().configuration());
        }
        return snapshot;
    }

    private ContractRecord header(String id, ContractSignCommand command, String digest, String actor, Instant now) {
        LocalDateTime at = LocalDateTime.ofInstant(now, clock.getZone());
        return new ContractRecord(
                id,
                command.merchantId(),
                command.productId(),
                command.planVersionId(),
                ContractStatus.NORMAL,
                1,
                1,
                command.requestKey(),
                digest,
                actor,
                at,
                at);
    }

    private String requestDigest(ContractSignCommand command) {
        Map<String, Object> value = new HashMap<>();
        value.put("merchantId", command.merchantId());
        value.put("productId", command.productId());
        value.put("planVersionId", command.planVersionId());
        value.put("values", command.values());
        value.put(
                "effectiveFrom",
                command.effectiveFrom() == null ? null : command.effectiveFrom().toString());
        value.put(
                "effectiveTo",
                command.effectiveTo() == null ? null : command.effectiveTo().toString());
        return codec.digest(value);
    }

    private MerchantContractDTO replay(ContractRecord existing, String digest) {
        if (!MessageDigest.isEqual(
                existing.requestDigest().getBytes(StandardCharsets.UTF_8), digest.getBytes(StandardCharsets.UTF_8))) {
            throw new CommonException(ContractResultCodeEnum.IDEMPOTENCY_CONFLICT);
        }
        return versionDTO(existing, revision(existing.id(), 1));
    }

    public MerchantContractRevision snapshot(ContractRecord header) {
        return decode(header, revision(header.id(), header.activeRevision()));
    }

    private ContractRevisionRecord revision(String id, int version) {
        return gateway.revision(id, version).orElseThrow(() -> new CommonException(ContractResultCodeEnum.NOT_FOUND));
    }

    private MerchantContractRevision decode(ContractRecord header, ContractRevisionRecord stored) {
        var snapshot = codec.read(stored.snapshot(), MerchantContractRevision.class);
        if (!snapshot.snapshotHash().equals(stored.snapshotHash())
                || !snapshot.merchantId().equals(header.merchantId())
                || !snapshot.productId().equals(header.productId())
                || !snapshot.contractId().equals(header.id())
                || snapshot.revision() != stored.revision()) {
            throw new CommonException(CommonResultCodeEnum.SYS_ERROR);
        }
        return snapshot;
    }

    private MerchantContractDTO toDTO(ContractRecord header) {
        return converter.toContract(header, snapshot(header));
    }

    @Transactional(readOnly = true)
    public MerchantContractDTO detail(String id) {
        return toDTO(gateway.find(id).orElseThrow(() -> new CommonException(ContractResultCodeEnum.NOT_FOUND)));
    }

    @Transactional(readOnly = true)
    public PageDTO<MerchantContractDTO> page(MerchantContractPageQuery query) {
        ContractIdentity.page(query.page(), query.size());
        var page = gateway.page(query.merchantId(), query.page(), query.size());
        return PageDTO.of(page.records().stream().map(this::toDTO).toList(), page.total(), query.page(), query.size());
    }

    @Transactional
    public MerchantContractDTO changeStatus(ContractStatusCommand command, String actor) {
        ContractIdentity.actor(actor);
        ContractStatus target = ContractStatus.valueOf(command.status());
        var header =
                gateway.find(command.id()).orElseThrow(() -> new CommonException(ContractResultCodeEnum.NOT_FOUND));
        if (header.status() == ContractStatus.TERMINATED) {
            throw new CommonException(ContractResultCodeEnum.INVALID_STATE);
        }
        if (header.generation() != command.expectedGeneration()) {
            throw new CommonException(ContractResultCodeEnum.CONFLICT);
        }
        if (header.status() != target) {
            gateway.updateStatus(header.id(), header.generation(), target);
        }
        return detail(command.id());
    }

    private ContractRecord load(String id) {
        return gateway.find(id).orElseThrow(() -> new CommonException(ContractResultCodeEnum.NOT_FOUND));
    }

    private ContractRecord lock(String id) {
        return gateway.lock(id).orElseThrow(() -> new CommonException(ContractResultCodeEnum.NOT_FOUND));
    }

    private MerchantContractDTO versionDTO(ContractRecord head, ContractRevisionRecord row) {
        var view = new ContractRecord(
                head.id(),
                head.merchantId(),
                head.productId(),
                row.planVersionId(),
                head.status(),
                head.generation(),
                head.activeRevision(),
                row.requestKey(),
                row.requestDigest(),
                row.signedBy(),
                row.createdAt(),
                head.updatedAt());
        return converter.toContract(view, decode(head, row));
    }

    @Override
    @Transactional(readOnly = true)
    public PageDTO<MerchantContractDTO> history(ContractHistoryQuery query) {
        var header = load(query.contractId());
        var page = gateway.history(header.id(), query.page(), query.size());
        return PageDTO.of(
                page.records().stream().map(row -> versionDTO(header, row)).toList(),
                page.total(),
                query.page(),
                query.size());
    }

    private void checkHead(ContractRecord head, long generation, int active) {
        if (head.status() != ContractStatus.NORMAL
                || head.generation() != generation
                || head.activeRevision() != active) {
            throw new CommonException(ContractResultCodeEnum.CONFLICT);
        }
    }

    private void checkDigest(String expected, String actual) {
        if (!Objects.equals(expected, actual)) {
            throw new CommonException(ContractResultCodeEnum.IDEMPOTENCY_CONFLICT);
        }
    }

    @Override
    public MerchantContractDTO append(ContractAppendCommand command, String actor) {
        var terms = command.terms();
        validate(terms, actor);
        String digest = codec.digest(Map.of(
                "base",
                command.baseRevision(),
                "generation",
                command.expectedGeneration(),
                "terms",
                requestDigest(terms),
                "contract",
                command.contractId()));
        var prior = gateway.signedRequest(command.contractId(), terms.requestKey());
        if (prior.isPresent()) {
            checkDigest(digest, prior.get().requestDigest());
            return versionDTO(load(command.contractId()), prior.get());
        }
        var plan = catalog.fetch(terms.planVersionId());
        return Objects.requireNonNull(transactions.execute(status -> {
            var profile = facts.load(terms.merchantId());
            var header = lock(command.contractId());
            var replay = gateway.signedRequest(header.id(), terms.requestKey());
            if (replay.isPresent()) {
                checkDigest(digest, replay.get().requestDigest());
                return versionDTO(header, replay.get());
            }
            checkHead(header, command.expectedGeneration(), command.baseRevision());
            if (!header.merchantId().equals(terms.merchantId())
                    || !header.productId().equals(terms.productId())) {
                throw new CommonException(ContractResultCodeEnum.CONTRACT_IDENTITY_MISMATCH);
            }
            requirePlan(plan);
            var now = clock.instant();
            var at = LocalDateTime.ofInstant(now, clock.getZone());
            int version = gateway.nextRevision(header.id());
            var signed = sign(header.id(), version, plan, terms, profile, now);
            var row = new ContractRevisionRecord(
                    ids.generate(),
                    header.id(),
                    version,
                    plan.id(),
                    terms.requestKey(),
                    digest,
                    actor,
                    codec.write(signed),
                    signed.snapshotHash(),
                    at,
                    at);
            gateway.append(header, row);
            return versionDTO(load(header.id()), row);
        }));
    }

    @Override
    @Transactional
    public MerchantContractDTO activate(ContractActivateCommand command, String actor) {
        ContractIdentity.actor(actor);
        var header = lock(command.contractId());
        var digest = codec.digest(Map.of(
                "contract",
                header.id(),
                "generation",
                command.expectedGeneration(),
                "from",
                command.expectedActiveRevision(),
                "to",
                command.targetRevision()));
        var replay = gateway.activationDigest(header.id(), command.requestKey());
        var row = revision(header.id(), command.targetRevision());
        if (replay.isPresent()) {
            checkDigest(digest, replay.get());
            return versionDTO(header, row);
        }
        checkHead(header, command.expectedGeneration(), command.expectedActiveRevision());
        var signed = decode(header, row);
        if (row.revision() <= header.activeRevision() || !signed.effectiveAt(clock.instant())) {
            throw new CommonException(ContractResultCodeEnum.INVALID_STATE);
        }
        if (signed.items().values().stream()
                        .anyMatch(item -> item.configuration().values().containsKey("trade.amountModel"))
                && current.publication(signed)
                        .filter(policy -> policy.activeAt(LocalDateTime.now(clock)))
                        .isEmpty()) {
            throw new CommonException(ContractResultCodeEnum.INVALID_STATE);
        }
        gateway.activate(header, row, ids.generate(), command.requestKey(), digest, actor);
        return versionDTO(load(header.id()), row);
    }

    @Override
    @Transactional
    public CheckoutPreviewDTO checkoutPreview(CheckoutPreviewQuery query) {
        var target = collections.target(query.codeId(), query.productId());
        var header = gateway.findByProduct(target.merchantId(), query.productId())
                .orElseThrow(() -> new CommonException(ContractResultCodeEnum.NOT_FOUND));
        var signed = snapshot(header);
        var items = signed.items().values().stream()
                .filter(item -> item.configuration().values().containsKey("trade.amountModel"))
                .toList();
        if (header.status() != ContractStatus.NORMAL
                || !signed.effectiveAt(clock.instant())
                || items.size() != 1
                || current.publication(signed)
                        .filter(policy -> policy.activeAt(LocalDateTime.now(clock)))
                        .isEmpty()) {
            throw new CommonException(ContractResultCodeEnum.NOT_FOUND);
        }
        var policy = new CommercialPolicyParser().parse(items.getFirst().configuration());
        var checkout = policy.checkout();
        var route = collections.resolve(target.merchantId(), query.productId(), target.storeId());
        var available = policy.channels().capabilities().stream()
                .flatMap(cap -> cap.methods().stream()
                        .filter(method -> route.allows(
                                cap.channel().name(), cap.accessMode().name(), method.name()))
                        .map(method -> cap.channel().name() + "/" + method.name()))
                .toList();
        var visible = checkout.optionRules().stream()
                .filter(option -> option.visible())
                .map(option -> option.channel().name() + "/" + option.method().name())
                .filter(available::contains)
                .toList();
        if (!checkout.staticQrEnabled()
                || visible.isEmpty()
                || (route.profileRef() == null && policy.channels().routingProfileRef() == null)) {
            throw new CommonException(ContractResultCodeEnum.NOT_FOUND);
        }
        return new CheckoutPreviewDTO(
                checkout.themeCode(), visible.contains("WECHAT/JSAPI"), target.merchantId(), target.storeName());
    }
}
