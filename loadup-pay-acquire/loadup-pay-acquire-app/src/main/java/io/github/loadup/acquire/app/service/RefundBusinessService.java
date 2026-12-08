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
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.NOT_FOUND;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.acquire.app.converter.AcquireOrderConverter;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.app.port.RefundBusinessStore;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Allocation;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Request;
import io.github.loadup.acquire.app.security.AcquireServiceActorProvider;
import io.github.loadup.acquire.app.security.MerchantNotificationActorProvider;
import io.github.loadup.acquire.client.command.AcquireRefundCommand;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.OrderFeeGateway;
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
import io.github.loadup.payment.client.command.RefundExecutionCommand;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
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
            long amount = command.amountMinor();
            if (amount <= 0
                    || amount > order.paidAmountMinor()
                    || !policy.partialAllowed() && amount != order.paidAmountMinor()) {
                throw new CommonException(AMOUNT_EXCEEDED);
            }
            var now = BusinessTime.external(LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS));
            String requestId = ids.generate();
            long remaining = amount;
            var allocations = new ArrayList<Allocation>();
            for (var capacity : refunds.capacities(order.id())) {
                var payment = capacity.payment();
                if (!now.isBefore(payment.succeededAt().plusSeconds(policy.windowSeconds()))) {
                    continue;
                }
                long portion = Math.min(remaining, capacity.availableMinor());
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
            refunds.insert(new Request(snapshot, command.reasonCode(), actor.principalId(), digest), allocations);
            events.publish(snapshot, allocations, refunds.summary(snapshot));
            for (var allocation : allocations) {
                var instruction = new RefundExecutionCommand(
                        allocation.id(),
                        requestId,
                        order.id(),
                        allocation.paymentId(),
                        snapshot.payeeMerchantId(),
                        allocation.amountMinor(),
                        snapshot.currency());
                tasks.submit(TaskSubmission.immediate(DISPATCH_TASK, allocation.id(), JsonUtil.toJson(instruction)));
            }
            return snapshot;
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
            if (!request.orderId().equals(result.orderId())
                    || !request.refundRequestId().equals(result.refundRequestId())
                    || !request.payeeMerchantId().equals(result.payeeMerchantId())
                    || !request.currency().equals(result.currency())
                    || !allocation.paymentId().equals(result.paymentId())
                    || allocation.amountMinor() != result.amountMinor()
                    || allocation.executionId() != null
                            && !allocation.executionId().equals(result.executionId())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            if (result.version() < allocation.executionVersion()) {
                return true;
            }
            if (result.version() == allocation.executionVersion()) {
                if (result.state() != allocation.state()
                        || !Objects.equals(result.evidenceId(), allocation.evidenceId())
                        || !Objects.equals(result.succeededAt(), allocation.succeededAt())) {
                    throw new CommonException(IDEMPOTENCY_CONFLICT);
                }
                return true;
            }
            if (allocation.terminal()) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var updated = new Allocation(
                    allocation.id(),
                    allocation.refundRequestId(),
                    allocation.paymentId(),
                    allocation.amountMinor(),
                    result.state(),
                    allocation.version() + 1,
                    result.executionId(),
                    result.version(),
                    result.evidenceId(),
                    allocation.createdAt(),
                    result.succeededAt());
            var next = summarize(request, refunds.allocations(request.refundRequestId()), updated);
            refunds.apply(allocation, result, next);
            OrderRefundSummaryEventDTO summary = updated.terminal() ? refunds.summary(next) : null;
            events.publish(next, List.of(updated), summary);
            if (updated.terminal()) {
                var now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
                notifyTerminal(next, updated, now);
                if (updated.state() == RefundState.SUCCEEDED) {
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
                    var balance = refunds.capacities(next.orderId()).stream()
                            .filter(value -> value.payment().paymentId().equals(updated.paymentId()))
                            .findFirst()
                            .orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                    events.restoreLimit(new RefundFinancialEvidence(
                            1,
                            updated.id(),
                            next.refundRequestId(),
                            updated.version(),
                            updated.evidenceId(),
                            updated.amountMinor(),
                            balance.refundedMinor(),
                            balance.version(),
                            updated.succeededAt(),
                            balance.payment()));
                }
            }
            return true;
        });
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
            RefundRequestSnapshotDTO request, List<Allocation> allocations, Allocation updated) {
        long succeeded = 0;
        long failed = 0;
        int unknown = 0;
        boolean started = false;
        for (var previous : allocations) {
            var allocation = previous.id().equals(updated.id()) ? updated : previous;
            started |= allocation.state() != RefundState.INIT;
            switch (allocation.state()) {
                case SUCCEEDED -> succeeded += allocation.amountMinor();
                case FAILED -> failed += allocation.amountMinor();
                case UNKNOWN -> unknown++;
                default -> {}
            }
        }
        String state = "INIT";
        if (succeeded == request.amountMinor()) {
            state = "SUCCEEDED";
        } else if (failed == request.amountMinor()) {
            state = "FAILED";
        } else if (succeeded + failed == request.amountMinor()) {
            state = "PARTIAL_SUCCEEDED";
        } else if (started) {
            state = "PROCESSING";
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
                request.sourceVersion() + 1);
    }
}
