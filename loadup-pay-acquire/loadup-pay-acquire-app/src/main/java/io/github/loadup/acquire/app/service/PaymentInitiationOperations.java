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
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ORDER_NOT_PAYABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.PAYMENT_EXPIRED;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.acquire.app.converter.PaymentInitiationConverter;
import io.github.loadup.acquire.app.model.payment.support.PaymentInputExpiryPolicy;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.app.port.PaymentAcceptanceClient;
import io.github.loadup.acquire.app.port.PaymentAcceptanceRequest;
import io.github.loadup.acquire.app.port.PaymentClosureClient;
import io.github.loadup.acquire.app.port.PaymentInitiationCodec;
import io.github.loadup.acquire.client.command.PaymentStartCommand;
import io.github.loadup.acquire.client.dto.PaymentStartDTO;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.PaymentInitiationGateway;
import io.github.loadup.acquire.domain.model.AllocationState;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.acquire.domain.model.StoredPaymentAllocation;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.payment.ChannelIdentityInteractionDTO;
import io.github.loadup.contracts.payment.ChannelPaymentSubject;
import io.github.loadup.contracts.payment.ChannelPaymentWindow;
import io.github.loadup.contracts.payment.H5SceneInteractionDTO;
import io.github.loadup.contracts.payment.NoInteractionDTO;
import io.github.loadup.contracts.payment.PayerClientIp;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentCodeInteractionDTO;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentInputDTO;
import io.github.loadup.contracts.payment.PaymentInputExpiryDisposition;
import io.github.loadup.contracts.payment.PaymentInteractionDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentState;
import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Shared reservation and acceptance workflow for payment initiation. */
@Service
public class PaymentInitiationOperations {
    private final OrderCreationGateway orders;
    private final PaymentInitiationGateway allocations;
    private final OrderCreationCodec ordersCodec;
    private final PaymentInitiationCodec codec;
    private final PaymentAcceptanceClient payment;
    private final PaymentClosureClient closure;
    private final PaymentInitiationConverter converter;
    private final OrderCreationTransactions transactions;
    private final IdGenerator ids;
    private final Validator validator;
    private final Clock clock;
    private final OrderSnapshotEvents snapshots;
    private final AllocationRecoveryQueue recovery;

    public PaymentInitiationOperations(
            OrderCreationGateway orders,
            PaymentInitiationGateway allocations,
            OrderCreationCodec ordersCodec,
            PaymentInitiationCodec codec,
            PaymentAcceptanceClient payment,
            PaymentClosureClient closure,
            PaymentInitiationConverter converter,
            OrderCreationTransactions transactions,
            IdGenerator ids,
            Validator validator,
            Clock clock,
            OrderSnapshotEvents snapshots,
            AllocationRecoveryQueue recovery) {
        this.orders = orders;
        this.allocations = allocations;
        this.ordersCodec = ordersCodec;
        this.codec = codec;
        this.payment = payment;
        this.closure = closure;
        this.converter = converter;
        this.transactions = transactions;
        this.ids = ids;
        this.validator = validator;
        this.clock = clock;
        this.snapshots = snapshots;
        this.recovery = recovery;
    }

    PaymentStartDTO start(PaymentInitiationPrincipal actor, PaymentStartCommand command) {
        if (command == null || !validator.validate(command).isEmpty()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        validateInteraction(command.choice(), command.interaction());
        return transactions.guarded(() -> {
            DomainChecks.id(command.orderId());
            DomainChecks.text(command.actionKey(), 128);
            String actorScope = actor.actionScope();
            StoredPaymentAllocation stored = transactions.writeLocal(() -> {
                var order = orders.lockOrder(command.orderId());
                actor.authorize(order, false);
                String digest = digest(actor, actorScope, command, order);
                var prior = allocations.findAction(command.orderId(), actorScope, command.actionKey());
                if (prior.isPresent()) {
                    var value = prior.get();
                    if (!value.callerScopeHash().equals(actor.scopeHash())) {
                        throw new CommonException(ACTION_FORBIDDEN);
                    }
                    var intent = converter.toIntent(
                            command,
                            value.allocation().id(),
                            value.allocation().paymentId(),
                            actorScope,
                            digest,
                            order.order().amount().getCurrencyValue());
                    value.allocation().requireSameAction(command.orderId(), intent);
                    var frozen = codec.decode(value);
                    var original = ordersCodec.decodeAdmission(order.admissionPayload(), order.payloadHash());
                    if (!frozen.admittedTerms().equals(converter.toAdmitted(order, original))) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    if (!frozen.choice().equals(command.choice())) {
                        throw new CommonException(IDEMPOTENCY_CONFLICT);
                    }
                    if (value.allocation().state() == AllocationState.INIT) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    if (value.allocation().state() == AllocationState.HELD
                            && (order.order().paymentReservedMinor()
                                            < value.allocation().amount().getCent()
                                    || order.order().reservedPaymentCount() < 1)) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    return value;
                }
                actor.authorize(order, true);
                if (command.choice().requiresH5Scene() && !(command.interaction() instanceof H5SceneInteractionDTO)) {
                    throw new CommonException(INVALID_ARGUMENT);
                }
                var initiated = now();
                var admission = ordersCodec.decodeAdmission(order.admissionPayload(), order.payloadHash());
                if (!order.order()
                        .canAcceptNewPayment(
                                initiated, admission.terms().order().waitSeconds())) {
                    throw new CommonException(ORDER_NOT_PAYABLE);
                }
                // Older admissions can predate the cross-policy check. Never block an original replay.
                var timing = admission.terms().order();
                var refund = admission.terms().refund();
                if (refund.enabled()
                        && !refund.partialAllowed()
                        && command.amountMinor() < order.order().amount().getCent()
                        && !order.order()
                                .unpaidAction()
                                .collectionEndsBeforeRefundExpiry(
                                        timing.maxWaitSeconds(),
                                        timing.extensionMaxSeconds(),
                                        refund.windowSeconds())) {
                    throw new CommonException(ORDER_NOT_PAYABLE);
                }
                var choice = command.choice();
                if (admission.terms().capabilities().stream()
                        .noneMatch(c ->
                                c.channel() == choice.channel() && c.methods().contains(choice.method()))) {
                    throw new CommonException(UNSUPPORTED_CAPABILITY);
                }
                var channelSubject = ChannelPaymentSubject.derive(order.subject(), choice);
                var deadline = ChannelPaymentWindow.cap(
                        choice.channel(), initiated, order.order().paymentDeadline(initiated, timing.waitSeconds()));
                var intent = converter.toIntent(
                        command,
                        ids.generate(),
                        ids.generate(),
                        actorScope,
                        digest,
                        order.order().amount().getCurrencyValue());
                var change = order.order().reservePayment(intent, initiated);
                var execute = converter.toAcceptance(
                        order,
                        change.allocation(),
                        command,
                        converter.toAdmitted(order, admission),
                        channelSubject,
                        BusinessTime.external(deadline));
                if (!validator.validate(execute).isEmpty()) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                String payload = codec.encode(execute);
                var allocation = converter.toStored(
                        change.allocation(), actor.scopeHash(), payload, ordersCodec.checksum(payload));
                allocations.reserve(change.order(), allocation, order.order().version());
                recovery.register(allocation, initiated);
                snapshots.publish(change.order().id(), change.order().version());
                return allocation;
            });
            // No transaction spans the network. Failure leaves the original hold and exact command
            // recoverable.
            PaymentAcceptanceRequest execute = codec.decode(stored);
            if (stored.allocation().state() == AllocationState.RELEASED
                    && stored.allocation().paymentSourceVersion() == 0) {
                throw new CommonException(ORDER_NOT_PAYABLE);
            }
            if (!(command.interaction() instanceof NoInteractionDTO)) {
                if (stored.allocation().state() != AllocationState.HELD && execute.preparedInputRef() == null) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                var prepared = payment.prepareInput(
                        converter.toInputPreparation(execute, command.actionKey(), command.interaction()));
                validatePrepared(prepared);
                if (execute.preparedInputRef() == null) {
                    // Only the opaque reference is attached locally. Raw input never enters the order
                    // database.
                    var reference = prepared.inputRef();
                    stored = transactions.writeLocal(
                            () -> attachInput(actor, command.orderId(), command.actionKey(), reference));
                    execute = codec.decode(stored);
                } else if (!execute.preparedInputRef().equals(prepared.inputRef())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
            }
            // Preparation may race with a committed close while the network call is in flight.
            if (stored.allocation().state() == AllocationState.RELEASED
                    && stored.allocation().paymentSourceVersion() == 0) {
                throw new CommonException(ORDER_NOT_PAYABLE);
            }
            var result = stored.allocation().state() == AllocationState.HELD
                    ? payment.accept(execute)
                    : payment.detail(stored.allocation().paymentId());
            validateResult(execute, result);
            return converter.toStart(result);
        });
    }

    /**
     * Resume a committed intent using its frozen command, without preparing another input or
     * reserving money.
     */
    PaymentIntentRecovery recover(
            PaymentInitiationPrincipal actor,
            String orderId,
            String actionKey,
            long amountMinor,
            PaymentChoiceDTO choice) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        return transactions.guarded(() -> {
            DomainChecks.id(orderId);
            DomainChecks.text(actionKey, 128);
            if (amountMinor <= 0 || choice == null) {
                throw new CommonException(INVALID_ARGUMENT);
            }
            var known = transactions.writeLocal(() -> {
                var order = orders.lockOrder(orderId);
                actor.authorize(order, false);
                var prior = allocations.findAction(orderId, actor.actionScope(), actionKey);
                if (prior.isEmpty()) {
                    return Optional.<PaymentRecoveryPlan>empty();
                }
                var stored = prior.get();
                var allocation = stored.allocation();
                var execute = codec.decode(stored);
                if (!stored.callerScopeHash().equals(actor.scopeHash())) {
                    throw new CommonException(ACTION_FORBIDDEN);
                }
                if (!allocation.orderId().equals(orderId)
                        || !allocation.actorScope().equals(actor.actionScope())
                        || !allocation.actionKey().equals(actionKey)
                        || allocation.state() == AllocationState.INIT
                        || !execute.orderId().equals(orderId)
                        || !execute.payeeMerchantId().equals(order.order().payeeMerchantId())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                if (allocation.amount().getCent() != amountMinor
                        || !execute.choice().equals(choice)) {
                    throw new CommonException(IDEMPOTENCY_CONFLICT);
                }
                var admission = ordersCodec.decodeAdmission(order.admissionPayload(), order.payloadHash());
                if (!execute.admittedTerms().equals(converter.toAdmitted(order, admission))) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                if (allocation.state() == AllocationState.HELD
                        && (order.order().paymentReservedMinor() < amountMinor
                                || order.order().reservedPaymentCount() < 1)) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                // The v1 digest already commits the interaction kind. Only an exact NONE digest
                // proves input was
                // intentionally absent.
                boolean inputless = choice.method() == PaymentMethod.H5
                        && allocation
                                .requestDigest()
                                .equals(digest(
                                        actor,
                                        actor.actionScope(),
                                        converter.toInputlessStart(orderId, actionKey, amountMinor, choice),
                                        order));
                if (inputless && execute.preparedInputRef() != null) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                return Optional.of(new PaymentRecoveryPlan(stored, !inputless));
            });
            if (known.isEmpty()) {
                return new PaymentIntentRecovery(PaymentIntentRecovery.State.NOT_OBSERVED, null, null);
            }
            var plan = known.get();
            var stored = plan.allocation();
            var execute = codec.decode(stored);
            if (stored.allocation().state() == AllocationState.HELD
                    && !clock.instant().isBefore(execute.payableUntil().toInstant())) {
                return closeExpiredPayment(execute, plan.inputRequired() && execute.preparedInputRef() == null);
            }
            if (stored.allocation().state() == AllocationState.HELD
                    && plan.inputRequired()
                    && execute.preparedInputRef() == null) {
                var lookup = payment.lookupInput(converter.toInputLookup(execute, actionKey));
                if (lookup == null || lookup.found() != (lookup.input() != null)) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                if (!lookup.found()) {
                    if (clock.instant().isBefore(execute.payableUntil().toInstant())) {
                        return new PaymentIntentRecovery(PaymentIntentRecovery.State.INPUT_REQUIRED, null, null);
                    }
                    return closeExpiredPayment(execute, true);
                }
                validatePrepared(lookup.input());
                var reference = lookup.input().inputRef();
                // Preserve even an expired original input. Acceptance and execution keep enforcing its
                // original
                // deadline.
                stored = transactions.writeLocal(() -> attachInput(actor, orderId, actionKey, reference));
                execute = codec.decode(stored);
            }
            // Released/tombstoned intents are resolved by the existing outcome receipt, never
            // accepted again.
            if (stored.allocation().state() == AllocationState.HELD) {
                if (plan.inputRequired()) {
                    if (execute.preparedInputRef() == null) {
                        return new PaymentIntentRecovery(PaymentIntentRecovery.State.INPUT_REQUIRED, null, null);
                    }
                    var resolution = payment.expireInput(converter.toInputExpiry(execute, actionKey));
                    if (resolution == null
                            || !validator.validate(resolution).isEmpty()
                            || resolution.disposition() == null
                            || !execute.paymentId().equals(resolution.paymentId())
                            || !execute.orderId().equals(resolution.orderId())) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    if (resolution.disposition() == PaymentInputExpiryDisposition.EXPIRED_CLOSED) {
                        var proof = resolution.closed();
                        if (proof == null
                                || !validator.validate(proof).isEmpty()
                                || !proof.fenced()
                                || proof.fenceEpoch() < PaymentInputExpiryPolicy.FENCE_EPOCH
                                || proof.payment() != null
                                || proof.noCollectionEvidenceId() == null
                                || proof.noCollectionEvidenceId().isBlank()
                                || !execute.paymentId().equals(proof.paymentId())
                                || !execute.orderId().equals(proof.orderId())) {
                            throw new CommonException(SNAPSHOT_INVALID);
                        }
                        return new PaymentIntentRecovery(
                                PaymentIntentRecovery.State.RESOLVED, execute.paymentId(), proof);
                    }
                    if (resolution.closed() != null) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    if (resolution.disposition() == PaymentInputExpiryDisposition.PAYMENT_EXISTS) {
                        return new PaymentIntentRecovery(
                                PaymentIntentRecovery.State.RESOLVED, execute.paymentId(), null);
                    }
                }
                // Exact original idempotent acceptance; no current route, interaction or financial
                // identity is
                // substituted.
                try {
                    validateResult(execute, payment.accept(execute));
                } catch (CommonException failure) {
                    if (failure.getResultCode() != PAYMENT_EXPIRED) {
                        throw failure;
                    }
                    // Payment may cross the deadline after the local check. Only the fence proves absence.
                    return closeExpiredPayment(execute, false);
                }
            }
            return new PaymentIntentRecovery(
                    PaymentIntentRecovery.State.RESOLVED, stored.allocation().paymentId(), null);
        });
    }

    private PaymentIntentRecovery closeExpiredPayment(PaymentAcceptanceRequest execute, boolean missingPreparation) {
        // Preserve the existing close identity for missing preparations, including lost replies.
        var response = closure.close(
                missingPreparation
                        ? converter.toPreparationExpiryClose(execute)
                        : converter.toPaymentDeadlineClose(execute));
        if (response == null
                || !validator.validate(response).isEmpty()
                || !response.fenced()
                || !execute.paymentId().equals(response.paymentId())
                || !execute.orderId().equals(response.orderId())
                || response.fenceEpoch() < PaymentInputExpiryPolicy.FENCE_EPOCH) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if (response.payment() != null) {
            validateResult(execute, response.payment());
            return new PaymentIntentRecovery(PaymentIntentRecovery.State.RESOLVED, execute.paymentId(), null);
        }
        if (response.noCollectionEvidenceId() == null
                || response.noCollectionEvidenceId().isBlank()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return new PaymentIntentRecovery(PaymentIntentRecovery.State.RESOLVED, execute.paymentId(), response);
    }

    private StoredPaymentAllocation attachInput(
            PaymentInitiationPrincipal actor, String orderId, String actionKey, String inputRef) {
        var order = orders.lockOrder(orderId);
        actor.authorize(order, false);
        var current = allocations
                .findAction(orderId, actor.actionScope(), actionKey)
                .orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        if (!current.callerScopeHash().equals(actor.scopeHash())
                || !current.allocation().orderId().equals(orderId)
                || !current.allocation().actorScope().equals(actor.actionScope())
                || !current.allocation().actionKey().equals(actionKey)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var original = codec.decode(current);
        if (original.preparedInputRef() != null) {
            if (!original.preparedInputRef().equals(inputRef)) {
                throw new CommonException(IDEMPOTENCY_CONFLICT);
            }
            return current;
        }
        if (current.allocation().state() != AllocationState.HELD
                || current.allocation().paymentSourceVersion() != 0
                || order.order().state() != AcquireOrderState.PENDING) {
            throw new CommonException(ORDER_NOT_PAYABLE);
        }
        String payload = codec.encode(converter.withPreparedInput(original, inputRef));
        var prepared = converter.withPreparedIntent(current, payload, ordersCodec.checksum(payload));
        allocations.attachInput(current, prepared);
        return prepared;
    }

    private void validatePrepared(PaymentInputDTO prepared) {
        if (prepared == null
                || !validator.validate(prepared).isEmpty()
                || prepared.inputRef() == null
                || prepared.inputDigest() == null
                || !prepared.inputDigest().matches("[0-9a-f]{64}")
                || prepared.expiresAt() == null) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        DomainChecks.id(prepared.inputRef());
    }

    static void validateInteraction(PaymentChoiceDTO choice, PaymentInteractionDTO interaction) {
        boolean valid = switch (choice.method()) {
            case H5 ->
                interaction instanceof NoInteractionDTO
                        || (interaction instanceof H5SceneInteractionDTO scene
                                && PayerClientIp.isValid(scene.payerClientIp()));
            case PAYMENT_CODE -> interaction instanceof PaymentCodeInteractionDTO;
            case JSAPI ->
                interaction instanceof ChannelIdentityInteractionDTO identity && identity.channel() == choice.channel();
        };
        if (!valid) {
            throw new CommonException(INVALID_ARGUMENT);
        }
    }

    private String digest(
            PaymentInitiationPrincipal actor, String scope, PaymentStartCommand command, StoredAcquireOrder order) {
        var canonical = new StringBuilder();
        for (String field : List.of(
                "acquire.payment-start.v1",
                actor.scopeHash(),
                scope,
                command.orderId(),
                command.actionKey(),
                Long.toString(command.amountMinor()),
                order.order().amount().getCurrencyValue(),
                command.choice().channel().name(),
                command.choice().method().name(),
                switch (command.interaction()) {
                    case NoInteractionDTO ignored -> "NONE";
                    case PaymentCodeInteractionDTO ignored -> "PAYMENT_CODE";
                    case ChannelIdentityInteractionDTO ignored -> "CHANNEL_IDENTITY";
                    case H5SceneInteractionDTO ignored -> "H5_SCENE";
                },
                order.admission().requestDigest())) {
            canonical
                    .append(field.getBytes(StandardCharsets.UTF_8).length)
                    .append(':')
                    .append(field);
        }
        return ordersCodec.checksum(canonical.toString());
    }

    private void validateResult(PaymentAcceptanceRequest execute, PaymentExecutionDTO result) {
        if (result == null
                || !validator.validate(result).isEmpty()
                || result.state() == null
                || result.version() < 0
                || result.initiatedAt() == null
                || !execute.paymentId().equals(result.paymentId())
                || !execute.orderId().equals(result.orderId())
                || !execute.allocationId().equals(result.allocationId())
                || execute.amountMinor() != result.amountMinor()
                || !execute.currency().equals(result.currency())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if (result.state() == PaymentState.INIT
                && (result.activeAttemptId() != null
                        || result.action() != null
                        || result.terminalEvidenceId() != null
                        || result.version() != 0)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if ((result.state() == PaymentState.CLOSED
                        || result.state() == PaymentState.FAILED
                        || result.state() == PaymentState.SUCCEEDED)
                && result.terminalEvidenceId() == null) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }

    private record PaymentRecoveryPlan(StoredPaymentAllocation allocation, boolean inputRequired) {
        @Override
        public String toString() {
            return ToStringAsJson.reflectionToString(this);
        }
    }
}
