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
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.INVALID_STATE;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.NOT_FOUND;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.UNSUPPORTED_POLICY;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.TransactionGuard;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.commercial.ContractReference;
import io.github.loadup.contracts.commercial.admission.AdmissionDecision;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionAuthorizeCommand;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionDTO;
import io.github.loadup.contracts.commercial.plan.TypedValue;
import io.github.loadup.contracts.commercial.policy.CommercialPolicyParser;
import io.github.loadup.contracts.commercial.terms.AcquiringTermsDTO;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.merchantcenter.client.contract.facade.OrderAdmissionFacade;
import io.github.loadup.merchantcenter.contract.app.converter.OrderAdmissionConverter;
import io.github.loadup.merchantcenter.contract.app.model.ActivatedLimitPolicy;
import io.github.loadup.merchantcenter.contract.app.model.AdmissionEligibility;
import io.github.loadup.merchantcenter.contract.app.model.CompiledAcquiringTerms;
import io.github.loadup.merchantcenter.contract.app.model.EncodedAcquiringTerms;
import io.github.loadup.merchantcenter.contract.app.port.CollectionGateway;
import io.github.loadup.merchantcenter.contract.app.port.CompiledTermsCodec;
import io.github.loadup.merchantcenter.contract.app.port.CurrentContractGateway;
import io.github.loadup.merchantcenter.contract.app.port.CustomerEligibilityLookup;
import io.github.loadup.merchantcenter.contract.app.security.ProductActor;
import io.github.loadup.merchantcenter.contract.app.security.ProductActorProvider;
import io.github.loadup.merchantcenter.contract.domain.gateway.OrderAdmissionGateway;
import io.github.loadup.merchantcenter.contract.domain.model.AdmissionIntent;
import io.github.loadup.merchantcenter.contract.domain.model.ContractAdmissionState;
import io.github.loadup.merchantcenter.contract.domain.model.ContractDecision;
import io.github.loadup.merchantcenter.contract.domain.model.ContractRecord;
import io.github.loadup.merchantcenter.contract.domain.model.ContractRuntimeResolver;
import io.github.loadup.merchantcenter.contract.domain.model.ContractStatus;
import io.github.loadup.merchantcenter.contract.domain.model.MerchantContract;
import io.github.loadup.merchantcenter.contract.domain.model.MerchantContractFacts;
import io.github.loadup.merchantcenter.contract.domain.model.MerchantContractRevision;
import io.github.loadup.merchantcenter.contract.domain.model.MerchantEligibilityFacts;
import io.github.loadup.merchantcenter.contract.domain.model.OrderAdmission;
import io.github.loadup.merchantcenter.contract.domain.model.StoredOrderAdmission;
import io.github.loadup.merchantcenter.contract.domain.policy.OrderAdmissionPolicy;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Implements durable order admission against contracts and merchant eligibility. */
@Service
public class OrderAdmissionService implements OrderAdmissionFacade {
    private final CommercialPolicyParser policies = new CommercialPolicyParser();
    private final ProductActorProvider actors;
    private final OrderAdmissionGateway admissions;
    private final CurrentContractGateway contracts;
    private final CustomerEligibilityLookup customer;
    private final AcquiringTermsCompiler compiler;
    private final CompiledTermsCodec codec;
    private final OrderAdmissionConverter converter;
    private final Validator validator;
    private final IdGenerator ids;
    private final CollectionGateway collections;
    private final Clock clock;
    private final String staticProduct;
    private final long materializeSeconds;
    private final TransactionTemplate transaction;
    private final OrderAdmissionPolicy policy = new OrderAdmissionPolicy();

    public OrderAdmissionService(
            ProductActorProvider actors,
            OrderAdmissionGateway admissions,
            CurrentContractGateway contracts,
            CustomerEligibilityLookup customer,
            AcquiringTermsCompiler compiler,
            CompiledTermsCodec codec,
            OrderAdmissionConverter converter,
            Validator validator,
            IdGenerator ids,
            CollectionGateway collections,
            Clock clock,
            @Value("${loadup.modules.merchantcenter.materialize-seconds:300}") long materializeSeconds,
            @Value("${STATIC_QR_PRODUCT_ID:}") String staticProduct,
            PlatformTransactionManager transactionManager) {
        this.staticProduct = staticProduct;
        if (materializeSeconds < 1 || materializeSeconds > 86400) {
            throw new IllegalArgumentException("Product materialization window must be between 1 and 86400 seconds");
        }
        this.actors = actors;
        this.admissions = admissions;
        this.contracts = contracts;
        this.customer = customer;
        this.compiler = compiler;
        this.codec = codec;
        this.converter = converter;
        this.validator = validator;
        this.ids = ids;
        this.collections = collections;
        this.clock = clock;
        this.materializeSeconds = materializeSeconds;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private static Map<String, TypedValue> trustedFacts(AdmissionEligibility eligibility, AdmissionIntent intent) {
        Map<String, TypedValue> values = new HashMap<>();
        eligibility
                .merchantFacts()
                .forEach((key, value) -> values.put(
                        key,
                        "merchant.active".equals(key)
                                ? TypedValue.bool(Boolean.parseBoolean(value))
                                : TypedValue.text(value)));
        values.put("transaction.amountMinor", TypedValue.integer(intent.amount().getCent()));
        values.put("transaction.currency", TypedValue.text(intent.amount().getCurrencyValue()));
        return Map.copyOf(values);
    }

    @Override
    public OrderAdmissionDTO authorize(OrderAdmissionAuthorizeCommand command) {
        validate(command);
        ProductActor actor = requireActor("pay:product:admit");
        // Admission owns the transaction shared with the local merchant authorization check.
        TransactionGuard.requireAbsent(INVALID_STATE);
        return invoke(actor, () -> {
            AdmissionIntent intent = new AdmissionIntent(
                    command.orderId(),
                    command.payeeMerchantId(),
                    command.productId(),
                    command.requestDigest(),
                    PaymentAmounts.cnyAmount(command.amountMinor(), command.currency()),
                    command.requestedDueAt() == null ? null : BusinessTime.local(command.requestedDueAt()),
                    actor.scopeHash());
            var prior = admissions.findByOrder(intent.orderId());
            if (prior.isPresent()) {
                return replay(prior.get(), intent);
            }
            boolean staticQr = actor.permissions().contains("pay:acquire:static");
            if (staticQr != "cashier-static".equals(actor.principalId())
                    || staticQr
                            && (!"MERCHANT_APP".equals(actor.principalType())
                                    || !staticProduct.equals(intent.productId()))) {
                throw new CommonException(ACTION_FORBIDDEN);
            }
            String admissionId = ids.generate();
            try {
                StoredOrderAdmission stored = Objects.requireNonNull(transaction.execute(status -> {
                    var first = admissions.findByOrder(intent.orderId());
                    if (first.isPresent()) {
                        return checked(first.get(), intent);
                    }
                    var eligibility = customer.authorizeNewOrder(intent.payeeMerchantId());
                    var merchant = eligibility.decision();
                    var header = contracts.lockByProduct(intent.payeeMerchantId(), intent.productId());
                    // Serialize against both status changes and another admission waiting on
                    // this contract.
                    var afterLock = admissions.findByOrder(intent.orderId());
                    if (afterLock.isPresent()) {
                        return checked(afterLock.get(), intent);
                    }
                    Instant at = clock.instant().truncatedTo(ChronoUnit.MICROS);
                    LocalDateTime now = LocalDateTime.ofInstant(at, clock.getZone());
                    StoredOrderAdmission decision;
                    if (!merchant.eligible()) {
                        decision = denied(admissionId, intent, merchant.reasonCode(), merchant);
                    } else if (header.isEmpty()) {
                        decision = denied(admissionId, intent, "CONTRACT_NOT_FOUND", merchant);
                    } else {
                        decision = decide(
                                admissionId,
                                intent,
                                header.get(),
                                eligibility,
                                merchant,
                                at,
                                now,
                                staticQr,
                                command.storeId());
                    }
                    admissions.insert(decision);
                    return decision;
                }));
                return present(stored);
            } catch (Exception collision) {
                // TransactionTemplate has rolled back the losing insert before this fresh primary read.
                return replay(
                        admissions
                                .findByOrder(intent.orderId())
                                .orElseThrow(() -> new CommonException(DEPENDENCY_UNAVAILABLE)),
                        intent);
            }
        });
    }

    private StoredOrderAdmission decide(
            String id,
            AdmissionIntent intent,
            ContractRecord header,
            AdmissionEligibility eligibility,
            MerchantEligibilityFacts merchant,
            Instant at,
            LocalDateTime now,
            boolean staticQr,
            String storeId) {
        if (!header.merchantId().equals(intent.payeeMerchantId())
                || !header.productId().equals(intent.productId())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if (header.status() != ContractStatus.NORMAL) {
            return denied(id, intent, "CONTRACT_NOT_ADMISSIBLE", merchant);
        }
        MerchantContractRevision snapshot = contracts.snapshot(header);
        if (snapshot.revision() != header.activeRevision()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var selected = snapshot.items().entrySet().stream()
                .filter(entry -> entry.getValue().configuration().values().containsKey("trade.amountModel"))
                .toList();
        if (selected.size() != 1) {
            throw new CommonException(UNSUPPORTED_POLICY);
        }
        var item = selected.getFirst();
        var view = new MerchantContract(
                header.merchantId(),
                header.productId(),
                header.id(),
                header.status(),
                header.generation(),
                List.of(snapshot));
        ContractDecision runtime =
                new ContractRuntimeResolver().resolve(view, item.getKey(), at, trustedFacts(eligibility, intent));
        if (!runtime.allowed()) {
            return denied(id, intent, "CONTRACT_" + runtime.reason().name(), merchant);
        }
        ActivatedLimitPolicy publication = contracts.publication(snapshot).orElse(null);
        if (publication == null || !publication.activeAt(now)) {
            return denied(id, intent, "POLICY_NOT_ACTIVE", merchant);
        }
        var route = collections.resolve(intent.payeeMerchantId(), intent.productId(), storeId);
        AcquiringTermsDTO terms = compiler.compile(
                intent.productId(),
                LimitPolicyCompiler.forMerchant(
                        intent.payeeMerchantId(), policies.parse(runtime.configuration()), publication.policyId()),
                publication,
                storeId,
                route);
        if (terms == null) {
            return denied(id, intent, "COLLECTION_UNAVAILABLE", merchant);
        }
        if (staticQr && !terms.checkout().staticQrEnabled()) {
            return denied(id, intent, "STATIC_QR_DISABLED", merchant);
        }
        if (staticQr && !CollectionTerms.hasVisibleOption(terms)) {
            return denied(id, intent, "COLLECTION_UNAVAILABLE", merchant);
        }
        if (!policy.acceptsRequestedDeadline(
                intent, now, terms.order().maxWaitSeconds(), terms.order().unpaidAction())) {
            return denied(id, intent, "ORDER_DEADLINE_INVALID", merchant);
        }
        EncodedAcquiringTerms compiled = codec.encode(new CompiledAcquiringTerms(
                2,
                header.id(),
                snapshot.revision(),
                snapshot.snapshotHash(),
                terms,
                runtime.configuration().origins()));
        var reference = new ContractReference(
                header.id(), snapshot.revision(), header.generation(), snapshot.snapshotHash(), compiled.hash());
        var current = new MerchantContractFacts(
                header.merchantId(),
                reference,
                ContractAdmissionState.ACTIVE,
                LocalDateTime.ofInstant(snapshot.effectiveFrom(), clock.getZone()),
                snapshot.effectiveTo() == null
                        ? null
                        : LocalDateTime.ofInstant(snapshot.effectiveTo(), clock.getZone()),
                true);
        OrderAdmission admitted = policy.authorize(
                id,
                intent.orderId(),
                intent.payeeMerchantId(),
                intent.requestDigest(),
                current,
                merchant,
                now,
                now.plusSeconds(materializeSeconds));
        return new StoredOrderAdmission(
                intent, admitted, merchant.merchantVersion(), merchant.authorizationVersion(), compiled.json());
    }

    private StoredOrderAdmission denied(
            String id, AdmissionIntent intent, String reason, MerchantEligibilityFacts merchant) {
        return new StoredOrderAdmission(
                intent,
                new OrderAdmission(
                        id,
                        intent.orderId(),
                        intent.payeeMerchantId(),
                        intent.requestDigest(),
                        AdmissionDecision.DENIED,
                        reason,
                        null,
                        null,
                        null),
                merchant.merchantVersion(),
                merchant.authorizationVersion(),
                null);
    }

    @Override
    public OrderAdmissionDTO detail(IdQuery query) {
        validate(query);
        ProductActor actor = requireActor("pay:product:read");
        return invoke(actor, () -> {
            DomainChecks.id(query.id());
            StoredOrderAdmission stored =
                    admissions.findById(query.id()).orElseThrow(() -> new CommonException(NOT_FOUND));
            if (!actor.scopeHash().equals(stored.intent().callerScopeHash())) {
                throw new CommonException(ACTION_FORBIDDEN);
            }
            return present(stored);
        });
    }

    private OrderAdmissionDTO replay(StoredOrderAdmission stored, AdmissionIntent intent) {
        return present(checked(stored, intent));
    }

    private StoredOrderAdmission checked(StoredOrderAdmission stored, AdmissionIntent intent) {
        if (!stored.intent().callerScopeHash().equals(intent.callerScopeHash())) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        stored.intent().requireSame(intent);
        return stored;
    }

    private OrderAdmissionDTO present(StoredOrderAdmission stored) {
        AcquiringTermsDTO terms = stored.admission().decision() == AdmissionDecision.ADMITTED
                ? codec.decode(stored).terms()
                : null;
        return converter.toDTO(stored.admission(), terms);
    }

    private void validate(Object value) {
        if (value == null || !validator.validate(value).isEmpty()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
    }

    private ProductActor requireActor(String permission) {
        ProductActor actor = actors.current();
        if (!actor.permissions().contains(permission)) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        return actor;
    }

    private <T> T invoke(ProductActor actor, Supplier<T> work) {
        try {
            return work.get();
        } catch (DomainViolation violation) {
            throw new CommonException(
                    violation.reason() == DomainViolation.Reason.CONFLICT ? IDEMPOTENCY_CONFLICT : INVALID_ARGUMENT);
        } catch (DateTimeException invalidTime) {
            throw new CommonException(INVALID_ARGUMENT);
        }
    }
}
