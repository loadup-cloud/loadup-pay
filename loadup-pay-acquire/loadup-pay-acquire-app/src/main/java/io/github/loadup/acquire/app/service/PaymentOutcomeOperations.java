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
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.NOT_FOUND;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.acquire.app.converter.AcquireOrderConverter;
import io.github.loadup.acquire.app.converter.PaymentInitiationConverter;
import io.github.loadup.acquire.app.converter.PaymentProgressConverter;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.app.port.PaymentAcceptanceRequest;
import io.github.loadup.acquire.app.port.PaymentInitiationCodec;
import io.github.loadup.acquire.app.port.PaymentOutcomeClient;
import io.github.loadup.acquire.app.port.RefundBusinessStore;
import io.github.loadup.acquire.client.command.PaymentProgressRefreshCommand;
import io.github.loadup.acquire.client.dto.PaymentProgressDTO;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.OrderFeeGateway;
import io.github.loadup.acquire.domain.gateway.PaymentOutcomeGateway;
import io.github.loadup.acquire.domain.model.AllocationState;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.acquire.domain.model.StoredPaymentAllocation;
import io.github.loadup.acquire.domain.model.VerifiedPaymentOutcome;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.payment.PaymentCloseDTO;
import io.github.loadup.contracts.payment.PaymentOutcomeDTO;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.client.command.PaymentCloseCommand;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Shared trusted-fact application; caller authorization remains in each public use case. */
@Component
public class PaymentOutcomeOperations {
    private final OrderCreationGateway orders;
    private final PaymentOutcomeGateway allocations;
    private final RefundBusinessStore refunds;
    private final OrderFeeGateway fees;
    private final PaymentOutcomeClient payment;
    private final PaymentInitiationCodec codec;
    private final OrderCreationCodec orderCodec;
    private final PaymentInitiationConverter initiation;
    private final PaymentProgressConverter converter;
    private final AcquireOrderConverter orderConverter;
    private final OrderCreationTransactions transactions;
    private final IdGenerator ids;
    private final Validator validator;
    private final Clock clock;
    private final OrderSnapshotEvents snapshots;
    private final RefundBusinessEvents refundEvents;
    private final MerchantNotificationEvents notifications;

    public PaymentOutcomeOperations(
            OrderCreationGateway orders,
            PaymentOutcomeGateway allocations,
            RefundBusinessStore refunds,
            OrderFeeGateway fees,
            PaymentOutcomeClient payment,
            PaymentInitiationCodec codec,
            OrderCreationCodec orderCodec,
            PaymentInitiationConverter initiation,
            PaymentProgressConverter converter,
            AcquireOrderConverter orderConverter,
            OrderCreationTransactions transactions,
            IdGenerator ids,
            Validator validator,
            Clock clock,
            OrderSnapshotEvents snapshots,
            RefundBusinessEvents refundEvents,
            MerchantNotificationEvents notifications) {
        this.refundEvents = refundEvents;
        this.orders = orders;
        this.allocations = allocations;
        this.refunds = refunds;
        this.fees = fees;
        this.payment = payment;
        this.codec = codec;
        this.orderCodec = orderCodec;
        this.initiation = initiation;
        this.converter = converter;
        this.orderConverter = orderConverter;
        this.transactions = transactions;
        this.ids = ids;
        this.validator = validator;
        this.clock = clock;
        this.snapshots = snapshots;
        this.notifications = notifications;
    }

    PaymentProgressDTO refresh(OrderPaymentScope actor, PaymentProgressRefreshCommand query) {
        requireNoTransaction();
        return transactions.guarded(() -> {
            DomainChecks.id(query.orderId());
            DomainChecks.id(query.paymentId());
            var order = orders.findOrder(query.orderId()).orElseThrow(() -> new CommonException(NOT_FOUND));
            owned(actor, order);
            var allocation = allocations
                    .findPayment(query.orderId(), query.paymentId())
                    .orElseThrow(() -> new CommonException(NOT_FOUND));
            var command = bound(actor, order, allocation);
            var receipt = allocations.findReceipt(allocation.allocation().id());
            if (receipt.isPresent() && receipt.get().outcome().kind() == VerifiedPaymentOutcome.Kind.NOT_ACCEPTED) {
                try {
                    receipt.get().requireBoundTo(allocation.allocation());
                } catch (DomainViolation corrupt) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                // There is intentionally no payment record to fabricate or query after a tombstone.
                var current = converge(actor, command, receipt.get().outcome(), null);
                return converter.toProgress(null, orderConverter.toDTO(current, now()));
            }
            var response = payment.outcome(query.paymentId());
            var outcome = terminal(command, response);
            var current = converge(actor, command, outcome, response);
            return converter.toProgress(response.payment(), orderConverter.toDTO(current, now()));
        });
    }

    PaymentProgressDTO applyInputExpiry(
            OrderPaymentScope actor, String orderId, String paymentId, PaymentCloseDTO response) {
        requireNoTransaction();
        return transactions.guarded(() -> {
            var order = orders.findOrder(orderId).orElseThrow(() -> new CommonException(NOT_FOUND));
            owned(actor, order);
            var allocation =
                    allocations.findPayment(orderId, paymentId).orElseThrow(() -> new CommonException(NOT_FOUND));
            var command = bound(actor, order, allocation);
            if (response == null || response.payment() != null) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            applyClose(actor, initiation.toInputExpiryClose(command), response);
            return refresh(actor, new PaymentProgressRefreshCommand(orderId, paymentId));
        });
    }

    void applyClose(OrderPaymentScope actor, PaymentCloseCommand close, PaymentCloseDTO response) {
        requireNoTransaction();
        transactions.guarded(() -> {
            if (response == null
                    || !validator.validate(response).isEmpty()
                    || !response.paymentId().equals(close.paymentId())
                    || !response.orderId().equals(close.orderId())
                    || response.fenceEpoch() < close.fenceEpoch()
                    || !response.fenced()) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var order = orders.findOrder(close.orderId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            owned(actor, order);
            if (!close.payeeMerchantId().equals(order.order().payeeMerchantId())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var allocation = allocations
                    .findPayment(close.orderId(), close.paymentId())
                    .orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            var command = bound(actor, order, allocation);
            VerifiedPaymentOutcome outcome;
            if (response.payment() == null) {
                if (response.noCollectionEvidenceId() == null
                        || response.noCollectionEvidenceId().isBlank()) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                outcome = converter.toNotAccepted(command, response.noCollectionEvidenceId());
            } else {
                outcome = terminal(command, converter.toObserved(response.payment(), response.fenced()));
                String evidence = response.noCollectionEvidenceId();
                boolean noCollection = outcome != null && outcome.kind() == VerifiedPaymentOutcome.Kind.NO_COLLECTION;
                if (noCollection ? !outcome.evidenceId().equals(evidence) : evidence != null) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
            }
            PaymentOutcomeDTO observed = null;
            if (outcome != null && outcome.kind() == VerifiedPaymentOutcome.Kind.SUCCEEDED) {
                // Close has no collection timestamp. Verify the same immutable success outside the order lock.
                observed = payment.outcome(command.paymentId());
                if (observed == null || !response.payment().equals(observed.payment()) || !observed.executionFenced()) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
            }
            return converge(actor, command, outcome, observed);
        });
    }

    PaymentAcceptanceRequest bound(OrderPaymentScope actor, StoredAcquireOrder order, StoredPaymentAllocation stored) {
        if (!stored.callerScopeHash().equals(actor.scopeHash())) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        var command = codec.decode(stored);
        var original = orderCodec.decodeAdmission(order.admissionPayload(), order.payloadHash());
        if (!(stored.allocation().actorScope().equals("merchant/" + actor.scopeHash())
                        || stored.allocation().actorScope().matches("checkout/[A-Za-z0-9_-]{1,64}"))
                || !order.order().id().equals(command.orderId())
                || !order.order().payeeMerchantId().equals(command.payeeMerchantId())
                || !command.admittedTerms().equals(initiation.toAdmitted(order, original))) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return command;
    }

    private StoredAcquireOrder converge(
            OrderPaymentScope actor,
            PaymentAcceptanceRequest command,
            VerifiedPaymentOutcome outcome,
            PaymentOutcomeDTO observed) {
        var proof = outcome != null && outcome.kind() == VerifiedPaymentOutcome.Kind.SUCCEEDED
                ? collection(command, observed)
                : null;
        return transactions.writeLocal(() -> convergeLocked(actor, command, outcome, proof));
    }

    PaymentFinancialEvidence collection(PaymentAcceptanceRequest command, PaymentOutcomeDTO observed) {
        if (observed == null
                || observed.succeededAt() == null
                || observed.operationId() == null
                || !command.payeeMerchantId().equals(observed.payeeMerchantId())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        try {
            return converter.toCollection(observed);
        } catch (DomainViolation invalid) {
            throw new CommonException(SNAPSHOT_INVALID, invalid);
        }
    }

    StoredAcquireOrder convergeLocked(
            OrderPaymentScope actor,
            PaymentAcceptanceRequest command,
            VerifiedPaymentOutcome outcome,
            PaymentFinancialEvidence proof) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        var currentOrder = orders.lockOrder(command.orderId());
        owned(actor, currentOrder);
        var current = allocations
                .lockPayment(command.orderId(), command.paymentId())
                .orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        if (!command.equals(bound(actor, currentOrder, current))) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        boolean collected = outcome != null && outcome.kind() == VerifiedPaymentOutcome.Kind.SUCCEEDED;
        if (collected != (proof != null)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if (proof != null) {
            if (proof.state() != PaymentState.SUCCEEDED
                    || !proof.paymentId().equals(command.paymentId())
                    || !proof.orderId().equals(command.orderId())
                    || !proof.allocationId().equals(command.allocationId())
                    || !proof.payeeMerchantId().equals(command.payeeMerchantId())
                    || proof.amountMinor() != command.amountMinor()
                    || !proof.currency().equals(command.currency())
                    || proof.paymentVersion() != outcome.paymentVersion()
                    || !proof.terminalEvidenceId().equals(outcome.evidenceId())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
        }
        var receipt = allocations.findReceipt(current.allocation().id());
        if (receipt.isPresent()) {
            try {
                receipt.get().requireBoundTo(current.allocation());
                if (outcome == null) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                receipt.get().requireSameOutcome(outcome);
            } catch (DomainViolation corrupt) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            // Replays also repair a missing balance, without resetting existing reservations.
            if (proof != null) {
                refunds.reconcileCollection(proof);
            }
            return currentOrder;
        }
        if (current.allocation().state() != AllocationState.HELD
                || currentOrder.order().paymentReservedMinor()
                        < current.allocation().amount().getCent()
                || currentOrder.order().reservedPaymentCount() < 1) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if (outcome == null) {
            return currentOrder;
        }
        if (outcome.kind() == VerifiedPaymentOutcome.Kind.NOT_ACCEPTED
                ? current.allocation().paymentSourceVersion() != 0
                : outcome.paymentVersion() <= current.allocation().paymentSourceVersion()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var change = currentOrder.order().applyPaymentOutcome(current.allocation(), outcome);
        var accepted = converter.toReceipt(ids.generate(), current.allocation().id(), outcome, now());
        allocations.apply(change, current, accepted, currentOrder.order().version());
        if (proof != null) {
            refunds.registerCollection(proof);
            if (refunds.initializeSummary(proof.orderId())) {
                refundEvents.publishSummary(new OrderRefundSummaryEventDTO(
                        proof.orderId(), proof.payeeMerchantId(), proof.currency(), 0, 0, 0));
            }
        }
        if (change.order().state() == AcquireOrderState.PAID) {
            var admission = orderCodec.decodeAdmission(currentOrder.admissionPayload(), currentOrder.payloadHash());
            fees.confirmPaid(
                    change.order(), orderConverter.toFeePolicy(admission.terms().fee()), accepted.observedAt());
        }
        snapshots.publish(change.order().id(), change.order().version());
        notifications.payment(change.order().id(), outcome);
        return converter.withOrder(currentOrder, change.order());
    }

    VerifiedPaymentOutcome terminal(PaymentAcceptanceRequest command, PaymentOutcomeDTO response) {
        if (response == null || !validator.validate(response).isEmpty()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var value = response.payment();
        if (value == null
                || value.state() == null
                || value.version() < 0
                || value.initiatedAt() == null
                || !command.paymentId().equals(value.paymentId())
                || !command.orderId().equals(value.orderId())
                || !command.allocationId().equals(value.allocationId())
                || command.amountMinor() != value.amountMinor()
                || !command.currency().equals(value.currency())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        boolean succeeded = value.state() == PaymentState.SUCCEEDED;
        boolean noCollection = value.state() == PaymentState.FAILED || value.state() == PaymentState.CLOSED;
        if (!succeeded && !noCollection) {
            if (value.terminalEvidenceId() != null
                    || value.state() == PaymentState.INIT
                            && (value.version() != 0 || value.activeAttemptId() != null || value.action() != null)) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return null;
        }
        if (value.version() <= 0
                || value.action() != null
                || value.terminalEvidenceId() == null
                || value.terminalEvidenceId().isBlank()
                || succeeded
                        && (value.activeAttemptId() == null
                                || value.activeAttemptId().isBlank())
                || noCollection && !response.executionFenced()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return converter.toOutcome(
                value,
                succeeded ? VerifiedPaymentOutcome.Kind.SUCCEEDED : VerifiedPaymentOutcome.Kind.NO_COLLECTION,
                noCollection);
    }

    private void owned(OrderPaymentScope actor, StoredAcquireOrder order) {
        if (!order.callerScopeHash().equals(actor.scopeHash())) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
    }

    private void requireNoTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
    }
}
