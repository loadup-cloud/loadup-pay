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
package io.github.loadup.acquire.app.port;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Acquire's refund aggregates and the balances reserved by their fixed payment allocations. */
public interface RefundBusinessStore {

    record Capacity(PaymentFinancialEvidence payment, long refundedMinor, long reservedMinor, long version) {
        public long availableMinor() {
            return payment.amountMinor() - refundedMinor - reservedMinor;
        }
    }

    record Request(
            RefundRequestSnapshotDTO snapshot,
            String reasonCode,
            String applicant,
            String digest,
            String compensatesRequestId) {}

    record Allocation(
            String id,
            String refundRequestId,
            String paymentId,
            long amountMinor,
            RefundState state,
            long version,
            String executionId,
            long executionVersion,
            String evidenceId,
            OffsetDateTime createdAt,
            OffsetDateTime succeededAt) {

        public boolean terminal() {
            return state == RefundState.SUCCEEDED || state == RefundState.FAILED;
        }

        public RefundSnapshotEventDTO snapshot(RefundRequestSnapshotDTO request) {
            return new RefundSnapshotEventDTO(
                    id,
                    refundRequestId,
                    paymentId,
                    request.orderId(),
                    request.payeeMerchantId(),
                    amountMinor,
                    request.currency(),
                    state,
                    createdAt,
                    succeededAt,
                    version);
        }

        public Optional<Allocation> advance(RefundRequestSnapshotDTO request, ChannelRefundExecutionDTO result) {
            if (!request.orderId().equals(result.orderId())
                    || !request.refundRequestId().equals(result.refundRequestId())
                    || !request.payeeMerchantId().equals(result.payeeMerchantId())
                    || !request.currency().equals(result.currency())
                    || !paymentId.equals(result.paymentId())
                    || amountMinor != result.amountMinor()
                    || executionId != null && !executionId.equals(result.executionId())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            if (result.version() < executionVersion) {
                return Optional.empty();
            }
            if (result.version() == executionVersion) {
                if (result.state() != state
                        || !Objects.equals(result.evidenceId(), evidenceId)
                        || !Objects.equals(result.succeededAt(), succeededAt)) {
                    throw new CommonException(IDEMPOTENCY_CONFLICT);
                }
                return Optional.empty();
            }
            if (terminal()) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return Optional.of(new Allocation(
                    id,
                    refundRequestId,
                    paymentId,
                    amountMinor,
                    result.state(),
                    version + 1,
                    result.executionId(),
                    result.version(),
                    result.evidenceId(),
                    createdAt,
                    result.succeededAt()));
        }
    }

    boolean initializeSummary(String orderId);

    void registerCollection(PaymentFinancialEvidence payment);

    /** Called under the order lock for an already consumed allocation. */
    void reconcileCollection(PaymentFinancialEvidence payment);

    Optional<Request> byMerchantNumber(String merchantId, String merchantRefundNo);

    Request request(String id);

    Allocation allocation(String id);

    boolean blocked(String allocationId);

    Optional<Allocation> successor(String allocationId);

    List<Allocation> failedAllocations(String requestId);

    boolean hasCompensation(String requestId);

    Optional<Capacity> findCapacity(String paymentId);

    List<Capacity> capacities(String orderId);

    OrderRefundSummaryEventDTO summary(RefundRequestSnapshotDTO request);

    void insert(Request request, List<Allocation> allocations);

    /** Applies one transition and returns the updated original payment balance only for a successful refund. */
    Optional<Capacity> apply(Allocation allocation, ChannelRefundExecutionDTO result, RefundRequestSnapshotDTO next);
}
