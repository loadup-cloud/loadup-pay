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
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.NOT_FOUND;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.acquire.app.converter.PaymentEventConverter;
import io.github.loadup.acquire.app.port.PaymentEventCodec;
import io.github.loadup.acquire.app.port.PaymentOutcomeClient;
import io.github.loadup.acquire.app.security.AcquireServiceActor;
import io.github.loadup.acquire.app.security.AcquireServiceActorProvider;
import io.github.loadup.acquire.client.facade.PaymentOutcomeFacade;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.PaymentEventReceiptGateway;
import io.github.loadup.acquire.domain.gateway.PaymentOutcomeGateway;
import io.github.loadup.acquire.domain.model.PaymentEventReceipt;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.event.BusinessEventTypes;
import io.github.loadup.contracts.event.FrozenEventTypes;
import io.github.loadup.contracts.event.payment.PaymentOutcomeEventDTO;
import io.github.loadup.contracts.payment.PaymentOutcomeAckDTO;
import io.github.loadup.contracts.payment.PaymentOutcomeDTO;
import io.github.loadup.contracts.payment.PaymentState;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Applies payment outcome events to acquire orders. */
@Service
public class PaymentOutcomeEventService implements PaymentOutcomeFacade {
    public static final String TYPE = BusinessEventTypes.PAYMENT_OUTCOME;
    private final AcquireServiceActorProvider actors;
    private final PaymentOutcomeClient payment;
    private final OrderCreationGateway orders;
    private final PaymentOutcomeGateway allocations;
    private final PaymentEventReceiptGateway receipts;
    private final PaymentOutcomeOperations outcomes;
    private final PaymentEventCodec codec;
    private final PaymentEventConverter converter;
    private final OrderCreationTransactions transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final String paymentService;

    public PaymentOutcomeEventService(
            AcquireServiceActorProvider actors,
            PaymentOutcomeClient payment,
            OrderCreationGateway orders,
            PaymentOutcomeGateway allocations,
            PaymentEventReceiptGateway receipts,
            PaymentOutcomeOperations outcomes,
            PaymentEventCodec codec,
            PaymentEventConverter converter,
            OrderCreationTransactions transactions,
            IdGenerator ids,
            Clock clock,
            @Value("${loadup.modules.acquire.payment-service-id:payment}") String paymentService) {
        this.actors = actors;
        this.payment = payment;
        this.orders = orders;
        this.allocations = allocations;
        this.receipts = receipts;
        this.outcomes = outcomes;
        this.codec = codec;
        this.converter = converter;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
        this.paymentService = DomainChecks.id(paymentService);
    }

    @Override
    public PaymentOutcomeAckDTO accept(EventEnvelope<PaymentOutcomeEventDTO> event) {
        var actor = actors.current();
        if (!paymentService.equals(actor.serviceId()) || !actor.permissions().contains("pay:acquire:payment:outcome")) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        validate(event);
        return transactions.guarded(() -> {
            String digest = codec.digest(actor.serviceId(), event);
            var prior = receipts.find(event.deliveryId());
            if (prior.isPresent()) {
                return replay(actor, prior.get(), digest);
            }
            var data = event.data();
            var order = orders.findOrder(data.orderId()).orElseThrow(() -> new CommonException(NOT_FOUND));
            var allocation = allocations
                    .findPayment(data.orderId(), data.paymentId())
                    .orElseThrow(() -> new CommonException(NOT_FOUND));
            // Original ownership is restored from the stored order, never from an event-supplied
            // merchant scope.
            var owner = new OrderPaymentScope(order.callerScopeHash());
            var command = outcomes.bound(owner, order, allocation);
            if (!command.payeeMerchantId().equals(data.payeeMerchantId())
                    || !command.allocationId().equals(data.allocationId())
                    || command.amountMinor() != data.amountMinor()
                    || !command.currency().equals(data.currency())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            final PaymentOutcomeDTO observed;
            if (data.financialEvidence() != null) {
                observed = converter.toObserved(data.financialEvidence());
            } else if (data.state() == PaymentState.SUCCEEDED) {
                // A legacy settlement snapshot lacks the authoritative collection time.
                observed = payment.outcome(data.paymentId());
                if (observed == null
                        || !data.operationId().equals(observed.operationId())
                        || !data.payeeMerchantId().equals(observed.payeeMerchantId())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
            } else {
                var facts =
                        payment.facts(data.paymentId()); // Frozen legacy payloads still require source verification.
                if (facts == null
                        || !data.operationId().equals(facts.limitOperationId())
                        || !data.payeeMerchantId().equals(facts.payeeMerchantId())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                observed = converter.toObserved(facts);
            }
            var verified = outcomes.terminal(command, observed);
            if (verified == null
                    || observed.payment().state() != data.state()
                    || observed.payment().version() != data.paymentVersion()
                    || !observed.payment().terminalEvidenceId().equals(data.evidenceId())
                    || data.executionFenced() && !observed.executionFenced()) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var proof = data.state() == PaymentState.SUCCEEDED && data.financialEvidence() == null
                    ? outcomes.collection(command, observed)
                    : data.financialEvidence();
            return transactions.writeLocal(() -> {
                var existing = receipts.find(event.deliveryId());
                if (existing.isPresent()) {
                    return replay(actor, existing.get(), digest);
                }
                var changed = outcomes.convergeLocked(
                        owner,
                        command,
                        verified,
                        data.state() == PaymentState.SUCCEEDED ? proof : null);
                var accepted = converter.toReceipt(
                        ids.generate(),
                        event,
                        digest,
                        actor.serviceId(),
                        changed.order().version(),
                        LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone()));
                receipts.insert(accepted);
                return converter.toAck(accepted);
            });
        });
    }

    private PaymentOutcomeAckDTO replay(AcquireServiceActor actor, PaymentEventReceipt receipt, String digest) {
        if (!receipt.callerServiceId().equals(actor.serviceId())) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        if (!receipt.requestDigest().equals(digest)) {
            throw new CommonException(IDEMPOTENCY_CONFLICT);
        }
        return converter.toAck(receipt);
    }

    private void validate(EventEnvelope<PaymentOutcomeEventDTO> event) {
        try {
            if (event == null || event.data() == null) {
                throw new CommonException(INVALID_ARGUMENT);
            }
            event.data().requireEnvelope(event);
            if (!(FrozenEventTypes.accepts(TYPE, "pay.payment.outcome.acquire.v1", event.eventType())
                            || BusinessEventTypes.PAYMENT_FINANCIAL.equals(event.eventType()))
                    || !event.businessEventId().equals(event.data().evidenceId())
                    || !Set.of(PaymentState.SUCCEEDED, PaymentState.FAILED, PaymentState.CLOSED)
                            .contains(event.data().state())) {
                throw new CommonException(INVALID_ARGUMENT);
            }
        } catch (DomainViolation invalid) {
            throw new CommonException(INVALID_ARGUMENT);
        }
    }
}
