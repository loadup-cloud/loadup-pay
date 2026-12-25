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

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.AMOUNT_EXCEEDED;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.REFUND_REQUIRES_FINAL_ORDER;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.converter.AcquireOrderConverter;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.app.port.RefundBusinessStore;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Allocation;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Capacity;
import io.github.loadup.acquire.app.port.RefundBusinessStore.Request;
import io.github.loadup.acquire.app.security.AcquireServiceActor;
import io.github.loadup.acquire.app.security.MerchantNotificationActor;
import io.github.loadup.acquire.client.command.AcquireRefundCommand;
import io.github.loadup.acquire.client.enums.AcquireRecoveryKind;
import io.github.loadup.acquire.domain.gateway.OrderCreationGateway;
import io.github.loadup.acquire.domain.gateway.OrderFeeGateway;
import io.github.loadup.acquire.domain.model.ParentCloseEvidence;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.client.command.RefundExecutionCommand;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RefundBusinessServiceTest {
    private static final AcquireRefundCommand FULL =
            new AcquireRefundCommand("order", "refund-no", 10000, "RETURN", null);
    private static final String REQUEST_ID = "refund-request";
    private static final String ALLOCATION_ID = "allocation";
    private static final String EXECUTION_ID = "execution";
    private static final OffsetDateTime SUCCEEDED_AT = BusinessTime.external(CheckoutFixtures.NOW.minusMinutes(1));
    private final RefundBusinessStore refunds = mock(RefundBusinessStore.class);
    private final OrderCreationGateway orders = mock(OrderCreationGateway.class);
    private final OrderCreationCodec codec = mock(OrderCreationCodec.class);
    private final TaskTemplate tasks = mock(TaskTemplate.class);
    private final RefundBusinessEvents events = mock(RefundBusinessEvents.class);
    private final OrderCreationTransactions tx = mock(OrderCreationTransactions.class);
    private final OrderFeeGateway fees = mock(OrderFeeGateway.class);
    private final AcquireOrderConverter policies = mock(AcquireOrderConverter.class);
    private final MerchantNotificationEvents notifications = mock(MerchantNotificationEvents.class);
    private final AtomicInteger ids = new AtomicInteger();
    private final PaymentFinancialEvidence paid = new PaymentFinancialEvidence(
            1,
            "payment",
            "order",
            "pay-allocation",
            "limit",
            "merchant",
            10000,
            "CNY",
            PaymentState.SUCCEEDED,
            2,
            "paid-proof",
            "attempt",
            BusinessTime.external(CheckoutFixtures.NOW.minusMinutes(3)),
            BusinessTime.external(CheckoutFixtures.NOW.minusMinutes(2)),
            false);
    private final RefundBusinessService service = new RefundBusinessService(
            refunds,
            orders,
            codec,
            () -> new MerchantNotificationActor(
                    "MERCHANT_APP", "merchant-client", "merchant", Set.of(RefundBusinessService.CREATE_SCOPE)),
            () -> new AcquireServiceActor("payment", Set.of(RefundBusinessService.OUTCOME_SCOPE)),
            tx,
            tasks,
            events,
            fees,
            policies,
            notifications,
            () -> "generated-" + ids.incrementAndGet(),
            CheckoutFixtures.clock(CheckoutFixtures.NOW),
            "payment");

    @BeforeEach
    void setup() {
        when(tx.writeLocal(any()))
                .thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
        when(orders.lockOrder("order"))
                .thenReturn(CheckoutFixtures.order(
                        AcquireOrderState.PAID, UnpaidOrderAction.CLOSE, CheckoutFixtures.NOW.plusMinutes(1)));
        when(codec.decodeAdmission(any(), any())).thenReturn(CheckoutFixtures.admission());
        when(codec.checksum(any())).thenAnswer(call -> DigestUtils.sha256(call.<String>getArgument(0)));
        when(refunds.capacities("order")).thenReturn(List.of(new Capacity(paid, 0, 0, 0)));
    }

    @Test
    void oneFixedIntentRegistersOnePaymentAllocationAndIdenticalRetryReusesIt() {
        var summary = new OrderRefundSummaryEventDTO("order", "merchant", "CNY", 0, 10000, 1);
        when(refunds.summary(any())).thenReturn(summary);
        var snapshot = service.create(FULL);
        assertEquals("INIT", snapshot.state());
        var request = ArgumentCaptor.forClass(Request.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Allocation>> allocations = ArgumentCaptor.forClass(List.class);
        verify(refunds).insert(request.capture(), allocations.capture());
        assertEquals(snapshot, request.getValue().snapshot());
        assertEquals("merchant-client", request.getValue().applicant());
        var allocation = allocations.getValue().getFirst();
        assertEquals("payment", allocation.paymentId());
        assertEquals(10000L, allocation.amountMinor());
        verify(events).publish(eq(snapshot), eq(List.of(allocation)), eq(summary));

        when(refunds.byMerchantNumber("merchant", "refund-no")).thenReturn(Optional.of(request.getValue()));
        assertEquals(snapshot, service.create(FULL));
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(
                                CommonException.class,
                                () -> service.create(
                                        new AcquireRefundCommand("order", "refund-no", 9999, "RETURN", null)))
                        .getResultCode());
        verify(tasks).submit(any());
    }

    @Test
    void fullOnlyRefundRequiresFinalCollectionEvenAfterExpiryAndDuringClosing() {
        when(codec.decodeAdmission(any(), any())).thenReturn(CheckoutFixtures.admission(false));
        var full = new AcquireRefundCommand("order", "full", 2000, "RETURN", null);
        var retry = new AcquireRefundCommand("order", "retry", 2000, "RETURN", REQUEST_ID);
        for (var action : List.of(UnpaidOrderAction.CLOSE, UnpaidOrderAction.KEEP_PENDING)) {
            var pending =
                    CheckoutFixtures.order(AcquireOrderState.PENDING, action, CheckoutFixtures.NOW.minusMinutes(1));
            for (var stored :
                    List.of(pending, CheckoutFixtures.order(pending.order().requestClose()))) {
                when(orders.lockOrder("order")).thenReturn(stored);
                for (var request : List.of(full, retry)) {
                    assertSame(
                            REFUND_REQUIRES_FINAL_ORDER,
                            assertThrows(CommonException.class, () -> service.create(request))
                                    .getResultCode());
                }
            }
        }
        verify(refunds, never()).request(any());
        verify(refunds, never()).capacities(any());
        verify(refunds, never()).insert(any(), any());
        verifyNoInteractions(events, tasks);
    }

    @Test
    void replayOfAnAlreadyAcceptedRefundDoesNotReevaluateCollectionFinality() {
        when(orders.lockOrder("order"))
                .thenReturn(CheckoutFixtures.order(
                        AcquireOrderState.PENDING,
                        UnpaidOrderAction.KEEP_PENDING,
                        CheckoutFixtures.NOW.plusMinutes(1)));
        when(codec.decodeAdmission(any(), any())).thenReturn(CheckoutFixtures.admission(false));
        var command = new AcquireRefundCommand("order", "prior", 2000, "RETURN", null);
        var snapshot = new RefundRequestSnapshotDTO(
                REQUEST_ID, "order", "merchant", "prior", 2000, "CNY", "SUCCEEDED", 2000, 0, 0, SUCCEEDED_AT, 2);
        var prior = new Request(snapshot, "RETURN", "merchant-client", codec.checksum(JsonUtil.toJson(command)), null);
        when(refunds.byMerchantNumber("merchant", "prior")).thenReturn(Optional.of(prior));
        assertEquals(snapshot, service.create(command));
        verify(refunds, never()).capacities(any());
        verify(refunds, never()).insert(any(), any());
        verifyNoInteractions(events, tasks);
    }

    @Test
    void closedPartialCollectionCanRefundItsGrossReceiptsInFull() {
        var closing = CheckoutFixtures.order(
                        AcquireOrderState.PENDING, UnpaidOrderAction.CLOSE, CheckoutFixtures.NOW.plusMinutes(1))
                .order()
                .requestClose();
        var closed = closing.finishClose(new ParentCloseEvidence(closing.id(), closing.closeEpoch(), true, true));
        when(orders.lockOrder("order")).thenReturn(CheckoutFixtures.order(closed));
        when(codec.decodeAdmission(any(), any())).thenReturn(CheckoutFixtures.admission(false));
        var receipt = new PaymentFinancialEvidence(
                1,
                paid.paymentId(),
                paid.orderId(),
                paid.allocationId(),
                paid.operationId(),
                paid.payeeMerchantId(),
                closed.paidAmountMinor(),
                paid.currency(),
                paid.state(),
                paid.paymentVersion(),
                paid.terminalEvidenceId(),
                paid.activeAttemptId(),
                paid.initiatedAt(),
                paid.succeededAt(),
                true);
        when(refunds.capacities("order")).thenReturn(List.of(new Capacity(receipt, 0, 0, 0)));
        var partial = new AcquireRefundCommand("order", "partial", 1000, "RETURN", null);
        assertSame(
                AMOUNT_EXCEEDED,
                assertThrows(CommonException.class, () -> service.create(partial))
                        .getResultCode());
        var full = new AcquireRefundCommand("order", "full", 2000, "RETURN", null);
        assertEquals(2000L, service.create(full).amountMinor());
        verify(refunds).insert(any(), any());
        verify(tasks).submit(any());
    }

    @Test
    void fullOnlyOrderCanCompensateOnlyItsDefinitivelyFailedRemainderOnce() {
        when(codec.decodeAdmission(any(), any())).thenReturn(CheckoutFixtures.admission(false));
        var parent = new RefundRequestSnapshotDTO(
                REQUEST_ID,
                "order",
                "merchant",
                "original",
                10000,
                "CNY",
                "PARTIAL_SUCCEEDED",
                7000,
                3000,
                0,
                BusinessTime.external(CheckoutFixtures.NOW),
                2);
        when(refunds.request(REQUEST_ID)).thenReturn(new Request(parent, "RETURN", "applicant", "digest", null));
        when(refunds.failedAllocations(REQUEST_ID))
                .thenReturn(List.of(allocation(RefundState.FAILED, 1, 2, EXECUTION_ID, "proof", null)));
        when(refunds.capacities("order")).thenReturn(List.of(new Capacity(paid, 7000, 0, 2)));
        var retry = new AcquireRefundCommand("order", "retry", 3000, "RETURN", REQUEST_ID);
        assertThrows(
                CommonException.class,
                () -> service.create(new AcquireRefundCommand("order", "retry", 3000, "RETURN", null)));
        assertThrows(
                CommonException.class,
                () -> service.create(new AcquireRefundCommand("order", "retry", 2999, "RETURN", REQUEST_ID)));
        assertEquals(3000L, service.create(retry).amountMinor());
        when(refunds.hasCompensation(REQUEST_ID)).thenReturn(true);
        assertThrows(
                CommonException.class,
                () -> service.create(new AcquireRefundCommand("order", "retry2", 3000, "RETURN", REQUEST_ID)));
        verify(refunds).insert(any(), any());
        verify(tasks).submit(any());
    }

    @Test
    void missingOrExcessCollectionEvidenceCannotReserveEvenAPartialRefund() {
        var small = new AcquireRefundCommand("order", "small", 100, "RETURN", null);
        when(refunds.capacities("order")).thenReturn(List.of());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> service.create(small)).getResultCode());
        var row = new Capacity(paid, 0, 0, 0);
        when(refunds.capacities("order")).thenReturn(List.of(row, row));
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.create(small)).getResultCode());
        verify(refunds, never()).insert(any(), any());
        verifyNoInteractions(events, tasks);
    }

    @Test
    void anExistingReservationPreventsTheSameFundsBeingRefundedAgain() {
        when(refunds.capacities("order")).thenReturn(List.of(new Capacity(paid, 0, 10000, 1)));
        assertSame(
                AMOUNT_EXCEEDED,
                assertThrows(CommonException.class, () -> service.create(FULL)).getResultCode());
        verify(refunds, never()).insert(any(), any());
        verify(tasks, never()).submit(any());
    }

    @Test
    void unknownExecutionRecordsStateWithoutFeeOrLimitSideEffects() {
        var allocation = allocation(RefundState.INIT, 0, -1, null, null, null);
        givenCurrent(allocation, requestSnapshot());
        var result = execution(RefundState.UNKNOWN, 2, null, null);

        assertEquals(ALLOCATION_ID, service.accept(result));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Allocation>> published = ArgumentCaptor.forClass(List.class);
        verify(events).publish(any(), published.capture(), isNull());
        var updated = published.getValue().getFirst();
        assertEquals(RefundState.UNKNOWN, updated.state());
        assertEquals(1L, updated.version());
        assertEquals(EXECUTION_ID, updated.executionId());
        assertEquals(2L, updated.executionVersion());
        assertNull(updated.evidenceId());
        assertNull(updated.succeededAt());
        verify(refunds).apply(eq(allocation), eq(result), any());
        verify(events, never()).restoreLimit(any());
        verifyNoInteractions(fees, notifications);
    }

    @Test
    void unknownConvergesToSucceededOnceAndRestoresLimitWithFinancialEvidence() {
        acceptUnknown();

        when(refunds.summary(any())).thenReturn(new OrderRefundSummaryEventDTO("order", "merchant", "CNY", 7000, 0, 3));
        when(refunds.apply(any(), any(), any())).thenReturn(Optional.of(new Capacity(paid, 7000, 0, 6)));
        var result = execution(RefundState.SUCCEEDED, 3, "evidence", SUCCEEDED_AT);

        assertEquals(ALLOCATION_ID, service.accept(result));

        var requestSnapshots = ArgumentCaptor.forClass(RefundRequestSnapshotDTO.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Allocation>> successPublished = ArgumentCaptor.forClass(List.class);
        verify(events, times(2))
                .publish(
                        requestSnapshots.capture(),
                        successPublished.capture(),
                        nullable(OrderRefundSummaryEventDTO.class));
        assertEquals(2L, requestSnapshots.getValue().sourceVersion());
        assertEquals(0, requestSnapshots.getValue().unknownCount());
        assertEquals(3000L, requestSnapshots.getValue().succeededMinor());
        verify(refunds, never()).capacities(any());
        var succeeded = successPublished.getValue().getFirst();
        assertEquals(2L, succeeded.version());
        assertEquals(3L, succeeded.executionVersion());

        var evidence = ArgumentCaptor.forClass(RefundFinancialEvidence.class);
        verify(events).restoreLimit(evidence.capture());
        var restored = evidence.getValue();
        assertEquals(1, restored.schemaVersion());
        assertEquals(ALLOCATION_ID, restored.refundId());
        assertEquals(REQUEST_ID, restored.refundRequestId());
        assertEquals(2L, restored.refundVersion());
        assertEquals("evidence", restored.refundEvidenceId());
        assertEquals(3000L, restored.amountMinor());
        assertEquals(7000L, restored.cumulativePaymentRefundedMinor());
        assertEquals(6L, restored.paymentRefundVersion());
        assertEquals(result.succeededAt(), restored.refundedAt());
        assertEquals(paid, restored.payment());
        verify(fees).applyRefundBasis(any(), any(), eq(3L), eq(7000L), eq("evidence"), eq(CheckoutFixtures.NOW));
        verify(refunds, times(2)).apply(any(), any(), any());
    }

    @Test
    void replayedSuccessAndLateUnknownReturnOriginalAckWithoutReapplyingSideEffects() {
        acceptUnknown();

        when(refunds.summary(any())).thenReturn(new OrderRefundSummaryEventDTO("order", "merchant", "CNY", 7000, 0, 3));
        when(refunds.apply(any(), any(), any())).thenReturn(Optional.of(new Capacity(paid, 7000, 0, 6)));
        var success = execution(RefundState.SUCCEEDED, 3, "evidence", SUCCEEDED_AT);
        assertEquals(ALLOCATION_ID, service.accept(success));

        var snapshots = ArgumentCaptor.forClass(RefundRequestSnapshotDTO.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Allocation>> successPublished = ArgumentCaptor.forClass(List.class);
        verify(events, times(2))
                .publish(snapshots.capture(), successPublished.capture(), nullable(OrderRefundSummaryEventDTO.class));
        var currentRequest = snapshots.getValue();
        assertEquals(2L, currentRequest.sourceVersion());
        var current = successPublished.getValue().getFirst();
        assertEquals(2L, current.version());
        assertEquals(3L, current.executionVersion());
        givenCurrent(current, currentRequest);

        assertEquals(ALLOCATION_ID, service.accept(success));
        assertEquals(ALLOCATION_ID, service.accept(execution(RefundState.UNKNOWN, 2, null, null)));

        verify(refunds, times(2)).apply(any(), any(), any());
        verify(events, times(2)).publish(any(), any(), any());
        verify(fees).applyRefundBasis(any(), any(), eq(3L), eq(7000L), eq("evidence"), eq(CheckoutFixtures.NOW));
        verify(events).restoreLimit(any());
        verify(notifications, times(2)).refund(any(), any());
    }

    @Test
    void dispatchChecksPredecessorAndSkipsTerminalAllocation() {
        when(tx.readSnapshot(any()))
                .thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
        var command =
                new RefundExecutionCommand(ALLOCATION_ID, REQUEST_ID, "order", "payment", "merchant", 3000, "CNY");
        givenCurrent(allocation(RefundState.INIT, 0, -1, null, null, null), requestSnapshot());
        when(refunds.blocked(ALLOCATION_ID)).thenReturn(true, false);
        assertThrows(CommonException.class, () -> service.skipDispatch(command));
        assertEquals(false, service.skipDispatch(command));
        givenCurrent(allocation(RefundState.FAILED, 1, 2, EXECUTION_ID, "failure", null), requestSnapshot());
        assertEquals(true, service.skipDispatch(command));
        verifyNoWriteSideEffects();
    }

    @Test
    void definitiveFailureDispatchesNextAllocationWithoutRestoringLimits() {
        var request = new RefundRequestSnapshotDTO(
                REQUEST_ID,
                "order",
                "merchant",
                "refund-no",
                10000,
                "CNY",
                "PROCESSING",
                0,
                0,
                1,
                BusinessTime.external(CheckoutFixtures.NOW),
                1);
        givenCurrent(allocation(RefundState.UNKNOWN, 1, 2, EXECUTION_ID, null, null), request);
        var successor = new Allocation(
                "second",
                REQUEST_ID,
                "other",
                7000,
                RefundState.INIT,
                0,
                null,
                -1,
                null,
                request.refundCreatedAt(),
                null);
        when(refunds.successor(ALLOCATION_ID)).thenReturn(Optional.of(successor));
        service.accept(execution(RefundState.FAILED, 3, "failure", null));
        verify(tasks).submit(any());
        verify(events, never()).restoreLimit(any());
        verifyNoInteractions(fees);
    }

    @Test
    void repeatedUnknownPreservesOtherAllocationsAndTheirTotals() {
        var request = new RefundRequestSnapshotDTO(
                REQUEST_ID,
                "order",
                "merchant",
                "refund-no",
                10000,
                "CNY",
                "PROCESSING",
                2000,
                1000,
                2,
                BusinessTime.external(CheckoutFixtures.NOW),
                5);
        givenCurrent(allocation(RefundState.UNKNOWN, 1, 2, EXECUTION_ID, null, null), request);

        service.accept(execution(RefundState.UNKNOWN, 3, null, null));

        var next = ArgumentCaptor.forClass(RefundRequestSnapshotDTO.class);
        verify(refunds).apply(any(), any(), next.capture());
        assertEquals(2, next.getValue().unknownCount());
        assertEquals(2000L, next.getValue().succeededMinor());
        assertEquals(1000L, next.getValue().failedMinor());
        assertEquals("PROCESSING", next.getValue().state());
        assertEquals(6L, next.getValue().sourceVersion());
        verify(refunds, never()).capacities(any());
        verifyNoInteractions(fees, notifications);
    }

    @Test
    void unknownCannotBeReleasedFromAnInconsistentRequest() {
        givenCurrent(allocation(RefundState.UNKNOWN, 1, 2, EXECUTION_ID, null, null), requestSnapshot());
        var failed = execution(RefundState.FAILED, 3, "failed", null);
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.accept(failed))
                        .getResultCode());
        verifyNoWriteSideEffects();
    }

    @Test
    void refusesToApplyMoreThanTheOutstandingRequestAmount() {
        var request = new RefundRequestSnapshotDTO(
                REQUEST_ID,
                "order",
                "merchant",
                "refund-no",
                10000,
                "CNY",
                "PROCESSING",
                6000,
                1001,
                0,
                BusinessTime.external(CheckoutFixtures.NOW),
                2);
        givenCurrent(allocation(RefundState.INIT, 0, -1, null, null, null), request);
        var success = execution(RefundState.SUCCEEDED, 3, "success", SUCCEEDED_AT);
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.accept(success))
                        .getResultCode());
        verifyNoWriteSideEffects();
    }

    @Test
    void successWithoutTheUpdatedBalanceCannotPublishOrRestoreLimit() {
        givenCurrent(allocation(RefundState.INIT, 0, -1, null, null, null), requestSnapshot());
        var success = execution(RefundState.SUCCEEDED, 3, "success", SUCCEEDED_AT);
        when(refunds.apply(any(), any(), any())).thenReturn(Optional.empty());
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.accept(success))
                        .getResultCode());
        verify(refunds, never()).capacities(any());
        verifyNoInteractions(events, fees, notifications);
    }

    @Test
    void sameVersionWithDifferentEvidenceConflictsWithoutSideEffects() {
        givenCurrent(
                allocation(RefundState.SUCCEEDED, 2, 3, EXECUTION_ID, "evidence-1", SUCCEEDED_AT), requestSnapshot());
        var result = execution(RefundState.SUCCEEDED, 3, "evidence-2", SUCCEEDED_AT);

        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> service.accept(result))
                        .getResultCode());
        verifyNoWriteSideEffects();
    }

    @Test
    void lowerVersionStillValidatesIdentity() {
        givenCurrent(allocation(RefundState.UNKNOWN, 1, 2, EXECUTION_ID, null, null), requestSnapshot());
        var result = execution("other-payment", 3000, RefundState.UNKNOWN, 1, null, null);

        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.accept(result))
                        .getResultCode());
        verifyNoWriteSideEffects();
    }

    @Test
    void higherVersionCannotOverwriteTerminalAllocation() {
        givenCurrent(
                allocation(RefundState.SUCCEEDED, 2, 3, EXECUTION_ID, "evidence-1", SUCCEEDED_AT), requestSnapshot());
        var result = execution(RefundState.SUCCEEDED, 4, "evidence-2", SUCCEEDED_AT);

        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> service.accept(result))
                        .getResultCode());
        verifyNoWriteSideEffects();
    }

    private Allocation acceptUnknown() {
        givenCurrent(allocation(RefundState.INIT, 0, -1, null, null, null), requestSnapshot());
        assertEquals(ALLOCATION_ID, service.accept(execution(RefundState.UNKNOWN, 2, null, null)));

        var snapshots = ArgumentCaptor.forClass(RefundRequestSnapshotDTO.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Allocation>> published = ArgumentCaptor.forClass(List.class);
        verify(events).publish(snapshots.capture(), published.capture(), isNull());
        var snapshot = snapshots.getValue();
        assertEquals("PROCESSING", snapshot.state());
        assertEquals(1, snapshot.unknownCount());
        assertEquals(1L, snapshot.sourceVersion());
        var unknown = published.getValue().getFirst();
        assertEquals(RefundState.UNKNOWN, unknown.state());
        assertEquals(1L, unknown.version());
        assertEquals(2L, unknown.executionVersion());
        givenCurrent(unknown, snapshot);
        return unknown;
    }

    private void givenCurrent(Allocation allocation, RefundRequestSnapshotDTO snapshot) {
        when(refunds.allocation(ALLOCATION_ID)).thenReturn(allocation);
        when(refunds.request(REQUEST_ID)).thenReturn(new Request(snapshot, "RETURN", "applicant", "digest", null));
    }

    private void verifyNoWriteSideEffects() {
        verify(refunds, never()).apply(any(), any(), any());
        verify(events, never()).publish(any(), any(), any());
        verify(events, never()).restoreLimit(any());
        verifyNoInteractions(fees, notifications);
    }

    @Test
    void refundDispatchRecoveryRespectsFifoAndTerminalState() {
        var pending = allocation(RefundState.INIT, 0, 0, null, null, null);
        givenCurrent(pending, requestSnapshot());
        var command = RefundBusinessService.instruction(requestSnapshot(), pending);
        var task = new TaskExecution(
                "native-task",
                RefundBusinessService.DISPATCH_TASK,
                ALLOCATION_ID,
                CheckoutFixtures.NOW,
                TaskStatus.FAILED,
                5,
                5,
                null,
                null,
                JsonUtil.toJson(command),
                null,
                null);
        var target = RefundTaskRecovery.parse(AcquireRecoveryKind.REFUND_DISPATCH, task);
        when(refunds.blocked(ALLOCATION_ID)).thenReturn(true, false);
        assertEquals(false, target.current().test(refunds));
        assertEquals(true, target.current().test(refunds));
        givenCurrent(allocation(RefundState.FAILED, 1, 1, "execution", "proof", null), requestSnapshot());
        assertEquals(true, target.current().test(refunds));
        when(tx.readSnapshot(any()))
                .thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
        assertEquals(true, service.skipDispatch(command));
        verifyNoWriteSideEffects();
    }

    @Test
    void restoreRecoveryAcceptsLaterBalanceButRejectsMissingEvidence() {
        var at = BusinessTime.external(CheckoutFixtures.NOW);
        givenCurrent(allocation(RefundState.SUCCEEDED, 1, 1, "execution", "proof", at), requestSnapshot());
        var evidence = new RefundFinancialEvidence(1, ALLOCATION_ID, REQUEST_ID, 1, "proof", 3000, 3000, 2, at, paid);
        var task = new TaskExecution(
                "native-task",
                RefundBusinessEvents.LIMIT_TASK,
                ALLOCATION_ID,
                CheckoutFixtures.NOW,
                TaskStatus.FAILED,
                5,
                5,
                null,
                null,
                JsonUtil.toJson(evidence),
                null,
                null);
        var target = RefundTaskRecovery.parse(AcquireRecoveryKind.REFUND_LIMIT_RESTORE, task);
        when(refunds.findCapacity("payment")).thenReturn(Optional.of(new Capacity(paid, 4000, 0, 4)));
        assertEquals(true, target.current().test(refunds));
        when(refunds.findCapacity("payment")).thenReturn(Optional.empty());
        assertThrows(CommonException.class, () -> target.current().test(refunds));
    }

    private static RefundRequestSnapshotDTO requestSnapshot() {
        return new RefundRequestSnapshotDTO(
                REQUEST_ID,
                "order",
                "merchant",
                "refund-no",
                3000,
                "CNY",
                "INIT",
                0,
                0,
                0,
                BusinessTime.external(CheckoutFixtures.NOW),
                0);
    }

    private static Allocation allocation(
            RefundState state,
            long version,
            long executionVersion,
            String executionId,
            String evidenceId,
            OffsetDateTime succeededAt) {
        return new Allocation(
                ALLOCATION_ID,
                REQUEST_ID,
                "payment",
                3000,
                state,
                version,
                executionId,
                executionVersion,
                evidenceId,
                BusinessTime.external(CheckoutFixtures.NOW),
                succeededAt);
    }

    private static ChannelRefundExecutionDTO execution(
            RefundState state, long version, String evidenceId, OffsetDateTime succeededAt) {
        return execution("payment", 3000, state, version, evidenceId, succeededAt);
    }

    private static ChannelRefundExecutionDTO execution(
            String paymentId,
            long amountMinor,
            RefundState state,
            long version,
            String evidenceId,
            OffsetDateTime succeededAt) {
        return new ChannelRefundExecutionDTO(
                EXECUTION_ID,
                ALLOCATION_ID,
                REQUEST_ID,
                "order",
                paymentId,
                "merchant",
                amountMinor,
                "CNY",
                state,
                version,
                evidenceId,
                succeededAt);
    }
}
