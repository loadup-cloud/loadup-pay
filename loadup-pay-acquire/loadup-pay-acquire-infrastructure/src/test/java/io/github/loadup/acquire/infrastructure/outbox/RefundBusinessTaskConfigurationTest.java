/*
 * Copyright (C) 2026 LoadUp Cloud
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
package io.github.loadup.acquire.infrastructure.outbox;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.port.RefundBusinessStore.Allocation;
import io.github.loadup.acquire.app.service.RefundBusinessEvents;
import io.github.loadup.acquire.app.service.RefundBusinessService;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskHandler;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.contracts.payment.limit.LimitRestoreDTO;
import io.github.loadup.contracts.payment.limit.LimitRestoreResult;
import io.github.loadup.limitcenter.client.command.LimitRefundRestoreCommand;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.payment.client.command.RefundExecutionCommand;
import io.github.loadup.payment.client.http.RefundExecutionHttpService;
import io.github.loadup.realtime.client.dto.ProjectionAckDTO;
import io.github.loadup.realtime.client.http.RealtimeHttpService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RefundBusinessTaskConfigurationTest {
    static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 21, 10, 0);
    static final Clock CLOCK = Clock.fixed(NOW.atZone(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC);
    static final OffsetDateTime OCCURRED_AT = NOW.atZone(ZoneOffset.UTC).toOffsetDateTime();
    static final Duration BUDGET = Duration.ofMillis(29_750);

    final HttpTemplate http = mock(HttpTemplate.class);
    final RefundExecutionHttpService payment = mock(RefundExecutionHttpService.class);
    final RefundBusinessService refunds = mock(RefundBusinessService.class);
    final RealtimeHttpService realtime = mock(RealtimeHttpService.class);
    final LimitCenterHttpService limitcenter = mock(LimitCenterHttpService.class);
    final RefundBusinessTaskConfiguration configuration = new RefundBusinessTaskConfiguration();
    final AtomicBoolean inDeadline = new AtomicBoolean();

    @BeforeEach
    void setup() {
        doAnswer(invocation -> {
                    inDeadline.set(true);
                    try {
                        return ((Supplier<?>) invocation.getArgument(1)).get();
                    } finally {
                        inDeadline.set(false);
                    }
                })
                .when(http)
                .withDeadline(any(), any());
    }

    TaskExecution task(String taskType, String bizId, String payload, LocalDateTime leaseUntil) {
        return new TaskExecution(
                "task-id",
                taskType,
                bizId,
                null,
                TaskStatus.RUNNING,
                1,
                8,
                leaseUntil,
                null,
                payload,
                NOW.toInstant(ZoneOffset.UTC),
                null);
    }

    @Test
    void dispatchRunsPaymentCallInsideTheLeaseDeadline() throws Exception {
        var command = new RefundExecutionCommand("allocation", "request", "order", "payment", "merchant", 100, "CNY");
        var response = new ChannelRefundExecutionDTO(
                "execution",
                "allocation",
                "request",
                "order",
                "payment",
                "merchant",
                100,
                "CNY",
                RefundState.PROCESSING,
                1,
                null,
                null);
        when(payment.accept(any())).thenAnswer(invocation -> {
            assertTrue(inDeadline.get());
            assertEquals(command, invocation.getArgument(0));
            return ServiceResult.success(response);
        });
        doAnswer(invocation -> {
                    assertTrue(inDeadline.get());
                    return null;
                })
                .when(refunds)
                .converge(response);
        var handler = configuration.dispatchRefundAllocation(payment, refunds, http, CLOCK);

        handler.handle(
                task(RefundBusinessService.DISPATCH_TASK, "allocation", JsonUtil.toJson(command), NOW.plusSeconds(30)));

        verify(http).withDeadline(eq(BUDGET), any());
        verify(payment).accept(command);
        verify(refunds).converge(response);
    }

    private List<TaskSubmission> publish(int count, boolean includeSummary) {
        var submitted = new ArrayList<TaskSubmission>();
        var queue = mock(TaskTemplate.class);
        when(queue.submit(any())).thenAnswer(call -> {
            TaskSubmission submission = call.getArgument(0);
            submitted.add(submission);
            return submission.bizId();
        });
        var sequence = new AtomicInteger();
        var events = new RefundBusinessEvents(queue, () -> "id-" + sequence.incrementAndGet(), CLOCK);
        var request = new RefundRequestSnapshotDTO(
                "request", "order", "merchant", "merchant-refund", count, "CNY", "INIT", 0, 0, 0, OCCURRED_AT, 0);
        var allocations = IntStream.range(0, count)
                .mapToObj(i -> new Allocation(
                        "refund-" + i,
                        "request",
                        "payment-" + i,
                        1,
                        RefundState.INIT,
                        0,
                        null,
                        -1,
                        null,
                        OCCURRED_AT,
                        null))
                .toList();
        events.publish(
                request,
                allocations,
                includeSummary ? new OrderRefundSummaryEventDTO("order", "merchant", "CNY", 0, count, 1) : null);
        return submitted;
    }

    private TaskExecution claim(TaskSubmission submission) {
        return task(submission.taskType(), submission.bizId(), submission.payload(), NOW.plusSeconds(30));
    }

    @Test
    void largeRefundHasOneBoundedDeliveryPerSnapshot() {
        var tasks = publish(3000, true);
        assertEquals(3002, tasks.size());
        assertEquals(3002L, tasks.stream().map(TaskSubmission::bizId).distinct().count());
        assertEquals(RefundBusinessEvents.REQUEST_TASK, tasks.getFirst().taskType());
        assertEquals(RefundBusinessEvents.SUMMARY_TASK, tasks.getLast().taskType());
        long bytes = 0;
        for (int i = 0; i < 3000; i++) {
            var allocation = tasks.get(i + 1);
            assertEquals(RefundBusinessEvents.ALLOCATION_TASK, allocation.taskType());
            int size = allocation.payload().getBytes(StandardCharsets.UTF_8).length;
            assertTrue(size < 4096);
            bytes += size;
        }
        assertTrue(bytes > 1_048_576);
    }

    @Test
    void lostAllocationAckRetriesOnlyThatSnapshotWithItsOriginalIdentity() throws Exception {
        var tasks = publish(2, true);
        var request = configuration.projectRefundRequest(realtime, http, CLOCK);
        var allocation = configuration.projectRefundAllocation(realtime, http, CLOCK);
        var summary = configuration.projectRefundSummary(realtime, http, CLOCK);
        when(realtime.refundRequest(any())).thenAnswer(call -> {
            assertTrue(inDeadline.get());
            return ack(call.getArgument(0));
        });
        when(realtime.refundSummary(any())).thenAnswer(call -> {
            assertTrue(inDeadline.get());
            return ack(call.getArgument(0));
        });
        var delivered = new ArrayList<EventEnvelope<RefundSnapshotEventDTO>>();
        when(realtime.refund(any())).thenAnswer(call -> {
            assertTrue(inDeadline.get());
            EventEnvelope<RefundSnapshotEventDTO> event = call.getArgument(0);
            delivered.add(event);
            if (delivered.size() == 1) {
                throw new IllegalStateException("ACK lost");
            }
            return delivered.size() == 2
                    ? ack(event, "STALE", event.aggregateVersion() + 1)
                    : ack(event, "DUPLICATE", event.aggregateVersion());
        });

        summary.handle(claim(tasks.getLast()));
        assertThrows(IllegalStateException.class, () -> allocation.handle(claim(tasks.get(1))));
        allocation.handle(claim(tasks.get(2)));
        request.handle(claim(tasks.getFirst()));
        allocation.handle(claim(tasks.get(1)));

        assertEquals(tasks.get(1).bizId(), delivered.getFirst().deliveryId());
        assertEquals(delivered.getFirst(), delivered.getLast());
        assertEquals("refund-1", delivered.get(1).data().refundId());
        verify(http, times(5)).withDeadline(eq(BUDGET), any());
        verify(realtime).refundRequest(any());
        verify(realtime).refundSummary(any());
        verify(realtime, times(3)).refund(any());
    }

    @Test
    void nonterminalProjectionRejectsWrongTaskIdentityAndUnrelatedAck() {
        var tasks = publish(1, false);
        assertEquals(2, tasks.size());
        var request = tasks.getFirst();
        var handler = configuration.projectRefundRequest(realtime, http, CLOCK);
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(
                                CommonException.class,
                                () -> handler.handle(
                                        task(request.taskType(), "wrong", request.payload(), NOW.plusSeconds(30))))
                        .getResultCode());
        assertSame(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> handler.handle(claim(tasks.getLast())))
                        .getResultCode());
        verifyNoInteractions(realtime);
        when(realtime.refundRequest(any())).thenReturn(ack(envelope(RefundRequestSnapshotDTO.TYPE, "wrong", "other")));
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> handler.handle(claim(request)))
                        .getResultCode());
    }

    @Test
    void limitRestoreRunsInsideTheLeaseDeadline() throws Exception {
        var paymentEvidence = new PaymentFinancialEvidence(
                1,
                "payment",
                "order",
                "allocation",
                "operation",
                "merchant",
                10_000L,
                "CNY",
                PaymentState.SUCCEEDED,
                3L,
                "payment-evidence",
                "payment-attempt",
                OCCURRED_AT,
                OCCURRED_AT.plusSeconds(10),
                false);
        var evidence = new RefundFinancialEvidence(
                1, "refund", "request", 2L, "refund-evidence", 2_500L, 4_000L, 4L, OCCURRED_AT, paymentEvidence);
        var command = new LimitRefundRestoreCommand(
                paymentEvidence.operationId(),
                paymentEvidence.paymentId(),
                evidence.refundId(),
                evidence.refundVersion(),
                evidence.refundEvidenceId(),
                evidence.amountMinor(),
                evidence.cumulativePaymentRefundedMinor(),
                paymentEvidence.currency(),
                evidence.refundEvidenceId(),
                evidence);
        var ack = new LimitRestoreDTO(
                command.operationId(),
                command.paymentId(),
                command.refundId(),
                command.refundVersion(),
                command.businessEventId(),
                command.refundEvidenceId(),
                command.cumulativePaymentRefundedMinor(),
                command.cumulativePaymentRefundedMinor(),
                evidence.paymentRefundVersion(),
                LimitRestoreResult.RESTORED,
                command.cumulativePaymentRefundedMinor(),
                false);
        when(limitcenter.restoreRefund(any())).thenAnswer(invocation -> {
            assertTrue(inDeadline.get());
            assertEquals(command, invocation.getArgument(0));
            return ServiceResult.success(ack);
        });
        var handler = configuration.restoreRefundLimit(limitcenter, http, CLOCK);

        handler.handle(task(
                RefundBusinessEvents.LIMIT_TASK, evidence.refundId(), JsonUtil.toJson(evidence), NOW.plusSeconds(30)));

        verify(http).withDeadline(eq(BUDGET), any());
        verify(limitcenter).restoreRefund(command);
    }

    @Test
    void everyRefundHandlerRequiresLiveLeaseBeforeTouchingHttp() throws Exception {
        var handlers = List.<TaskHandler>of(
                configuration.dispatchRefundAllocation(payment, refunds, http, CLOCK),
                configuration.projectRefundRequest(realtime, http, CLOCK),
                configuration.projectRefundAllocation(realtime, http, CLOCK),
                configuration.projectRefundSummary(realtime, http, CLOCK),
                configuration.restoreRefundLimit(limitcenter, http, CLOCK));
        for (var handler : handlers) {
            var missingLease = assertThrows(
                    CommonException.class, () -> handler.handle(task(handler.taskType(), "biz", "{}", null)));
            assertSame(INVALID_STATE, missingLease.getResultCode());
            var insufficientLease = assertThrows(
                    CommonException.class,
                    () -> handler.handle(task(handler.taskType(), "biz", "{}", NOW.plusNanos(250_000_000L))));
            assertSame(DEPENDENCY_UNAVAILABLE, insufficientLease.getResultCode());
        }
        verifyNoInteractions(http, payment, refunds, realtime, limitcenter);
    }

    @Test
    void downstreamFailureIsNotWrappedByTheDeadline() throws Exception {
        var failure = new IllegalStateException("payment unavailable");
        when(payment.accept(any())).thenThrow(failure);
        var handler = configuration.dispatchRefundAllocation(payment, refunds, http, CLOCK);
        var command = new RefundExecutionCommand("allocation", "request", "order", "payment", "merchant", 100, "CNY");

        var thrown = assertThrows(
                IllegalStateException.class,
                () -> handler.handle(task(
                        RefundBusinessService.DISPATCH_TASK,
                        "allocation",
                        JsonUtil.toJson(command),
                        NOW.plusSeconds(30))));

        assertSame(failure, thrown);
    }

    static <T> EventEnvelope<T> envelope(String eventType, String id, T data) {
        return new EventEnvelope<>(
                "delivery-" + id, "business-" + id, "acquire", eventType, 1, id, 1, OCCURRED_AT, data);
    }

    static ServiceResult<ProjectionAckDTO> ack(EventEnvelope<?> event) {
        return ack(event, "APPLIED", event.aggregateVersion());
    }

    static ServiceResult<ProjectionAckDTO> ack(EventEnvelope<?> event, String disposition, long projectedVersion) {
        return ServiceResult.success(new ProjectionAckDTO(
                event.deliveryId(),
                event.businessEventId(),
                event.producer(),
                event.aggregateId(),
                event.aggregateVersion(),
                projectedVersion,
                disposition,
                true));
    }
}
