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
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.AMOUNT_EXCEEDED;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.NOT_FOUND;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.REFUND_REQUIRES_FINAL_ORDER;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.acquire.app.converter.AcquireOrderConverter;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.app.port.RefundBusinessStore;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Allocation;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Capacity;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Request;
import io.github.loadup.acquire.app.security.AcquireServiceActorProvider;
import io.github.loadup.acquire.app.security.MerchantNotificationActorProvider;
import io.github.loadup.acquire.client.command.AcquireRefundCommand;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.OrderFeeGateway;
import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.commercial.terms.RefundAllocationPolicy;
import io.github.loadup.contracts.event.BusinessEventTypes;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.RefundFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundMerchantEventDTO;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.client.command.RefundExecutionCommand;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class RefundBusinessService {
    public static final String CREATE_SCOPE = "pay:acquire:refund:create";
    public static final String OUTCOME_SCOPE = "pay:acquire:refund:execution-outcome";
    public static final String DISPATCH_TASK = "pay.acquire.refund.dispatch.v1";

    private final RefundBusinessStore refunds;
    private final OrderCreationGateway orders;
    private final OrderCreationCodec codec;
    private final MerchantNotificationActorProvider merchants;
    private final AcquireServiceActorProvider services;
    private final OrderCreationTransactions transactions;
    private final TaskTemplate tasks;
    private final RefundBusinessEvents events;
    private final OrderFeeGateway fees;
    private final AcquireOrderConverter policies;
    private final MerchantNotificationEvents notifications;
    private final IdGenerator ids;
    private final Clock clock;
    private final String paymentService;

    public RefundBusinessService(
            RefundBusinessStore refunds,
            OrderCreationGateway orders,
            OrderCreationCodec codec,
            MerchantNotificationActorProvider merchants,
            AcquireServiceActorProvider services,
            OrderCreationTransactions transactions,
            TaskTemplate tasks,
            RefundBusinessEvents events,
            OrderFeeGateway fees,
            AcquireOrderConverter policies,
            MerchantNotificationEvents notifications,
            IdGenerator ids,
            Clock clock,
            @Value("${loadup.modules.acquire.payment-service-id:payment}") String paymentService) {
        this.refunds = refunds;
        this.orders = orders;
        this.codec = codec;
        this.merchants = merchants;
        this.services = services;
        this.transactions = transactions;
        this.tasks = tasks;
        this.events = events;
        this.fees = fees;
        this.policies = policies;
        this.notifications = notifications;
        this.ids = ids;
        this.clock = clock;
        this.paymentService = paymentService;
    }

    public RefundRequestSnapshotDTO create(AcquireRefundCommand command) {
        var actor = merchants.current();
        if (!actor.merchant() || !actor.permissions().contains(CREATE_SCOPE)) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        DomainChecks.id(command.orderId());
        DomainChecks.id(command.merchantRefundNo());
        DomainChecks.id(command.reasonCode());
        if (command.compensatesRequestId() != null) {
            DomainChecks.id(command.compensatesRequestId());
        }
        String digest = codec.checksum(JsonUtil.toJson(command));
        return transactions.writeLocal(() -> {
            var stored = orders.lockOrder(command.orderId());
            var order = stored.order();
            if (!order.payeeMerchantId().equals(actor.merchantId())) {
                throw new CommonException(NOT_FOUND);
            }
            var replay = refunds.byMerchantNumber(actor.merchantId(), command.merchantRefundNo());
            if (replay.isPresent()) {
                if (!replay.get().digest().equals(digest)) {
                    throw new CommonException(IDEMPOTENCY_CONFLICT);
                }
                return replay.get().snapshot();
            }
            var policy = codec.decodeAdmission(stored.admissionPayload(), stored.payloadHash())
                    .terms()
                    .refund();
            if (!policy.enabled()) {
                throw new CommonException(ACTION_FORBIDDEN);
            }
            if (policy.allocationPolicy() != RefundAllocationPolicy.FIFO) {
                throw new CommonException(UNSUPPORTED_CAPABILITY);
            }
            // The same order lock serializes reservations, payment outcomes and close completion.
            // Do not infer finality from a deadline or an empty set of current holds.
            if (!policy.partialAllowed() && !order.collectionFinalized()) {
                throw new CommonException(REFUND_REQUIRES_FINAL_ORDER);
            }
            long amount = command.amountMinor();
            if (amount <= 0
                    || amount > order.paidAmountMinor()
                    || command.compensatesRequestId() == null
                            && !policy.partialAllowed()
                            && amount != order.paidAmountMinor()) {
                throw new CommonException(AMOUNT_EXCEEDED);
            }
            var compensation = compensationPlan(
                    command,
                    actor.merchantId(),
                    order.amount().getCurrencyValue(),
                    policy.partialAllowed(),
                    order.paidAmountMinor());
            var now = BusinessTime.external(LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS));
            String requestId = ids.generate();
            long remaining = amount;
            var allocations = new ArrayList<Allocation>();
            var capacities = refunds.capacities(order.id());
            requireCompleteCollections(order, capacities);
            for (var capacity : capacities) {
                var payment = capacity.payment();
                if (!now.isBefore(payment.succeededAt().plusSeconds(policy.windowSeconds()))) {
                    continue;
                }
                long portion = command.compensatesRequestId() == null
                        ? Math.min(remaining, capacity.availableMinor())
                        : compensation.getOrDefault(payment.paymentId(), 0L);
                if (portion > remaining || portion > capacity.availableMinor()) {
                    throw new CommonException(AMOUNT_EXCEEDED);
                }
                if (portion > 0) {
                    allocations.add(new Allocation(
                            ids.generate(),
                            requestId,
                            payment.paymentId(),
                            portion,
                            RefundState.INIT,
                            0,
                            null,
                            -1,
                            null,
                            now,
                            null));
                    remaining -= portion;
                }
                if (remaining == 0) {
                    break;
                }
            }
            if (remaining != 0) {
                throw new CommonException(AMOUNT_EXCEEDED);
            }
            var snapshot = new RefundRequestSnapshotDTO(
                    requestId,
                    order.id(),
                    actor.merchantId(),
                    command.merchantRefundNo(),
                    amount,
                    order.amount().getCurrencyValue(),
                    "INIT",
                    0,
                    0,
                    0,
                    now,
                    0);
            refunds.insert(
                    new Request(
                            snapshot,
                            command.reasonCode(),
                            actor.principalId(),
                            digest,
                            command.compensatesRequestId()),
                    allocations);
            events.publish(snapshot, allocations, refunds.summary(snapshot));
            dispatch(snapshot, allocations.getFirst());
            return snapshot;
        });
    }

    // Validate every receipt before selecting even a small FIFO prefix. Expired and already
    // refunded payments still count towards gross receipts.
    private static void requireCompleteCollections(AcquireOrder order, List<Capacity> capacities) {
        long missing = order.paidAmountMinor();
        for (var capacity : capacities) {
            var payment = capacity.payment();
            if (payment.state() != PaymentState.SUCCEEDED
                    || !order.id().equals(payment.orderId())
                    || !order.payeeMerchantId().equals(payment.payeeMerchantId())
                    || !order.amount().getCurrencyValue().equals(payment.currency())
                    || payment.amountMinor() > missing) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            missing -= payment.amountMinor();
        }
        if (missing == 0 && capacities.size() == order.successfulPaymentCount()) {
            return;
        }
        if (missing > 0 && capacities.size() < order.successfulPaymentCount()) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        throw new CommonException(SNAPSHOT_INVALID);
    }

    private Map<String, Long> compensationPlan(
            AcquireRefundCommand command, String merchant, String currency, boolean partialAllowed, long paid) {
        String parentId = command.compensatesRequestId();
        if (parentId == null) {
            return Map.of();
        }
        var parent = refunds.request(parentId);
        var original = parent.snapshot();
        if (!merchant.equals(original.payeeMerchantId()) || !command.orderId().equals(original.orderId())) {
            throw new CommonException(NOT_FOUND);
        }
        if (!currency.equals(original.currency())
                || original.unknownCount() != 0
                || !("PARTIAL_SUCCEEDED".equals(original.state()) || "FAILED".equals(original.state()))
                || original.failedMinor() != command.amountMinor()
                || original.amountMinor() - original.succeededMinor() != original.failedMinor()
                || (!partialAllowed && parent.compensatesRequestId() == null && original.amountMinor() != paid)
                || refunds.hasCompensation(parentId)) {
            throw new CommonException(AMOUNT_EXCEEDED);
        }
        var plan = new HashMap<String, Long>();
        long remaining = command.amountMinor();
        for (var failed : refunds.failedAllocations(parentId)) {
            if (failed.state() != RefundState.FAILED
                    || !parentId.equals(failed.refundRequestId())
                    || failed.amountMinor() <= 0
                    || failed.amountMinor() > remaining
                    || plan.putIfAbsent(failed.paymentId(), failed.amountMinor()) != null) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            remaining -= failed.amountMinor();
        }
        if (remaining != 0) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return plan;
    }

    private static RefundExecutionCommand instruction(RefundRequestSnapshotDTO request, Allocation allocation) {
        return new RefundExecutionCommand(
                allocation.id(),
                request.refundRequestId(),
                request.orderId(),
                allocation.paymentId(),
                request.payeeMerchantId(),
                allocation.amountMinor(),
                request.currency());
    }

    private void dispatch(RefundRequestSnapshotDTO request, Allocation allocation) {
        tasks.submit(TaskSubmission.immediate(
                DISPATCH_TASK, allocation.id(), JsonUtil.toJson(instruction(request, allocation))));
    }

    public boolean skipDispatch(RefundExecutionCommand command) {
        return transactions.readSnapshot(() -> {
            var allocation = refunds.allocation(command.refundAllocationId());
            var request = refunds.request(allocation.refundRequestId()).snapshot();
            if (!command.equals(instruction(request, allocation)) || refunds.blocked(allocation.id())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return allocation.terminal();
        });
    }

    public String accept(ChannelRefundExecutionDTO result) {
        var actor = services.current();
        if (!paymentService.equals(actor.serviceId()) || !actor.permissions().contains(OUTCOME_SCOPE)) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        converge(result);
        return result.refundAllocationId();
    }

    public void converge(ChannelRefundExecutionDTO result) {
        transactions.writeLocal(() -> {
            var order = orders.lockOrder(result.orderId());
            var allocation = refunds.allocation(result.refundAllocationId());
            var request = refunds.request(allocation.refundRequestId()).snapshot();
            var advanced = allocation.advance(request, result);
            if (advanced.isEmpty()) {
                return true;
            }
            if (refunds.blocked(allocation.id())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var updated = advanced.get();
            var next = summarize(request, allocation, updated);
            var balance = refunds.apply(allocation, result, next);
            var evidence = updated.state() == RefundState.SUCCEEDED
                    ? financialEvidence(next, updated, balance.orElseThrow(() -> new CommonException(SNAPSHOT_INVALID)))
                    : null;
            OrderRefundSummaryEventDTO summary = updated.terminal() ? refunds.summary(next) : null;
            events.publish(next, List.of(updated), summary);
            if (updated.terminal()) {
                var now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
                notifyTerminal(next, updated, now);
                if ("PROCESSING".equals(next.state())) {
                    var successor =
                            refunds.successor(updated.id()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                    if (successor.state() != RefundState.INIT) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    dispatch(next, successor);
                }
                if (evidence != null) {
                    var policy = codec.decodeAdmission(order.admissionPayload(), order.payloadHash())
                            .terms()
                            .fee();
                    fees.applyRefundBasis(
                            order.order(),
                            policies.toFeePolicy(policy),
                            summary.refundSummaryVersion(),
                            summary.refundedMinor(),
                            result.evidenceId(),
                            now);
                    events.restoreLimit(evidence);
                }
            }
            return true;
        });
    }

    private static RefundFinancialEvidence financialEvidence(
            RefundRequestSnapshotDTO request, Allocation allocation, Capacity balance) {
        var payment = balance.payment();
        if (!allocation.paymentId().equals(payment.paymentId())
                || !request.orderId().equals(payment.orderId())
                || !request.payeeMerchantId().equals(payment.payeeMerchantId())
                || !request.currency().equals(payment.currency())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return new RefundFinancialEvidence(
                1,
                allocation.id(),
                request.refundRequestId(),
                allocation.version(),
                allocation.evidenceId(),
                allocation.amountMinor(),
                balance.refundedMinor(),
                balance.version(),
                allocation.succeededAt(),
                payment);
    }

    private void notifyTerminal(RefundRequestSnapshotDTO request, Allocation allocation, LocalDateTime now) {
        boolean success = allocation.state() == RefundState.SUCCEEDED;
        var child = new RefundMerchantEventDTO(
                "RefundOrder",
                allocation.id(),
                request.refundRequestId(),
                allocation.paymentId(),
                request.orderId(),
                request.payeeMerchantId(),
                request.merchantRefundNo(),
                allocation.amountMinor(),
                request.currency(),
                allocation.state().name(),
                success ? allocation.amountMinor() : 0L,
                success ? 0L : allocation.amountMinor(),
                allocation.version(),
                allocation.succeededAt());
        notifications.refund(
                events.envelope(BusinessEventTypes.REFUND_PROGRESS, allocation.id(), allocation.version(), child), now);
        if (request.succeededMinor() + request.failedMinor() == request.amountMinor()) {
            var completed = new RefundMerchantEventDTO(
                    "RefundRequest",
                    null,
                    request.refundRequestId(),
                    null,
                    request.orderId(),
                    request.payeeMerchantId(),
                    request.merchantRefundNo(),
                    request.amountMinor(),
                    request.currency(),
                    request.state(),
                    request.succeededMinor(),
                    request.failedMinor(),
                    request.sourceVersion(),
                    null);
            notifications.refund(
                    events.envelope(
                            BusinessEventTypes.REFUND_PROGRESS,
                            request.refundRequestId(),
                            request.sourceVersion(),
                            completed),
                    now);
        }
    }

    private RefundRequestSnapshotDTO summarize(
            RefundRequestSnapshotDTO request, Allocation before, Allocation updated) {
        // advance() already rejected replays, stale versions and changes to terminal allocations.
        long succeeded = request.succeededMinor();
        long failed = request.failedMinor();
        long outstanding = request.amountMinor() - succeeded - failed;
        int unknown = request.unknownCount();
        if (before.state() == RefundState.UNKNOWN) {
            unknown--;
        }
        // Every other unknown allocation must account for at least one minor unit.
        if (before.amountMinor() > outstanding
                || unknown < 0
                || unknown > outstanding - before.amountMinor()
                || !("INIT".equals(request.state()) || "PROCESSING".equals(request.state()))) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        switch (updated.state()) {
            case SUCCEEDED -> succeeded += updated.amountMinor();
            case FAILED -> failed += updated.amountMinor();
            case UNKNOWN -> unknown = Math.incrementExact(unknown);
            default -> {}
        }
        String state = updated.state() == RefundState.INIT ? request.state() : "PROCESSING";
        if (succeeded == request.amountMinor()) {
            state = "SUCCEEDED";
        } else if (failed == request.amountMinor()) {
            state = "FAILED";
        } else if (succeeded + failed == request.amountMinor()) {
            state = "PARTIAL_SUCCEEDED";
        }
        return new RefundRequestSnapshotDTO(
                request.refundRequestId(),
                request.orderId(),
                request.payeeMerchantId(),
                request.merchantRefundNo(),
                request.amountMinor(),
                request.currency(),
                state,
                succeeded,
                failed,
                unknown,
                request.refundCreatedAt(),
                Math.incrementExact(request.sourceVersion()));
    }
}
