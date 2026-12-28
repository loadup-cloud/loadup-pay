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

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.acquire.app.port.RefundBusinessStore;
import io.github.loadup.acquire.client.enums.AcquireRecoveryKind;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.contracts.event.acquire.OrderSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.RefundFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.payment.client.command.RefundExecutionCommand;
import java.util.function.Predicate;
import tools.jackson.core.type.TypeReference;

/** Decode only owned routes. Evaluate business state after acquiring the original order lock. */
record RefundTaskRecovery(String orderId, String merchantId, Predicate<RefundBusinessStore> current) {
    static RefundTaskRecovery parse(AcquireRecoveryKind kind, TaskExecution task) {
        try {
            return switch (kind) {
                case ORDER_PROJECTION -> {
                    check(OrderSnapshotEvents.DELIVERY_TYPE.equals(task.taskType()));
                    var event = envelope(task, new TypeReference<EventEnvelope<OrderSnapshotEventDTO>>() {});
                    event.data().requireEnvelope(event);
                    yield new RefundTaskRecovery(
                            event.data().orderId(), event.data().payeeMerchantId(), store -> true);
                }
                case REFUND_DISPATCH -> dispatch(task);
                case REFUND_LIMIT_RESTORE -> restore(task);
                case REFUND_PROJECTION -> projection(task);
                default -> throw new CommonException(SNAPSHOT_INVALID);
            };
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID, invalid);
        }
    }

    private static RefundTaskRecovery dispatch(TaskExecution task) {
        check(RefundBusinessService.DISPATCH_TASK.equals(task.taskType()));
        var command = JsonUtil.fromJson(task.payload(), RefundExecutionCommand.class);
        check(command.orderId() != null && command.payeeMerchantId() != null);
        check(command.refundAllocationId().equals(task.bizId()));
        return new RefundTaskRecovery(command.orderId(), command.payeeMerchantId(), store -> {
            var allocation = store.allocation(command.refundAllocationId());
            var request = store.request(allocation.refundRequestId()).snapshot();
            check(command.equals(RefundBusinessService.instruction(request, allocation)));
            // A callback may have completed the allocation after dispatch exhausted its retries.
            // The original handler acknowledges that task via skipDispatch without contacting Payment.
            return !store.blocked(allocation.id());
        });
    }

    private static RefundTaskRecovery restore(TaskExecution task) {
        check(RefundBusinessEvents.LIMIT_TASK.equals(task.taskType()));
        var evidence = JsonUtil.fromJson(task.payload(), RefundFinancialEvidence.class);
        check(evidence.refundId().equals(task.bizId()));
        var payment = evidence.payment();
        return new RefundTaskRecovery(payment.orderId(), payment.payeeMerchantId(), store -> {
            var allocation = store.allocation(evidence.refundId());
            check(allocation.id().equals(evidence.refundId())
                    && allocation.state() == RefundState.SUCCEEDED
                    && allocation.refundRequestId().equals(evidence.refundRequestId())
                    && allocation.paymentId().equals(payment.paymentId())
                    && allocation.version() == evidence.refundVersion()
                    && allocation.amountMinor() == evidence.amountMinor()
                    && evidence.refundEvidenceId().equals(allocation.evidenceId())
                    && evidence.refundedAt().equals(allocation.succeededAt()));
            // A later refund may already have advanced the balance. Preserve the original cumulative evidence.
            check(store.findCapacity(payment.paymentId()).stream()
                    .anyMatch(balance -> payment.equals(balance.payment())
                            && evidence.paymentRefundVersion() <= balance.version()
                            && (evidence.paymentRefundVersion() == balance.version()
                                    ? evidence.cumulativePaymentRefundedMinor() == balance.refundedMinor()
                                    : evidence.cumulativePaymentRefundedMinor() <= balance.refundedMinor())));
            return true;
        });
    }

    private static RefundTaskRecovery projection(TaskExecution task) {
        return switch (task.taskType()) {
            case RefundBusinessEvents.REQUEST_TASK -> {
                var event = envelope(task, new TypeReference<EventEnvelope<RefundRequestSnapshotDTO>>() {});
                event.data().requireEnvelope(event);
                yield new RefundTaskRecovery(
                        event.data().orderId(), event.data().payeeMerchantId(), store -> true);
            }
            case RefundBusinessEvents.ALLOCATION_TASK -> {
                var event = envelope(task, new TypeReference<EventEnvelope<RefundSnapshotEventDTO>>() {});
                event.data().requireEnvelope(event);
                yield new RefundTaskRecovery(
                        event.data().orderId(), event.data().payeeMerchantId(), store -> true);
            }
            case RefundBusinessEvents.SUMMARY_TASK -> {
                var event = envelope(task, new TypeReference<EventEnvelope<OrderRefundSummaryEventDTO>>() {});
                event.data().requireEnvelope(event);
                yield new RefundTaskRecovery(
                        event.data().orderId(), event.data().payeeMerchantId(), store -> true);
            }
            default -> throw new CommonException(SNAPSHOT_INVALID);
        };
    }

    private static <T> EventEnvelope<T> envelope(TaskExecution task, TypeReference<EventEnvelope<T>> type) {
        var event = JsonUtil.fromJson(task.payload(), type);
        check(event.deliveryId().equals(task.bizId()));
        return event;
    }

    private static void check(boolean valid) {
        if (!valid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }
}
