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

import io.github.loadup.acquire.app.service.RefundBusinessEvents;
import io.github.loadup.acquire.app.service.RefundBusinessService;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskHandler;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.contracts.event.BusinessEventTypes;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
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
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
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
            return SuccessResponse.of(response);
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

    @Test
    void projectionUsesOneLeaseDeadlineForEveryRealtimeCall() throws Exception {
        var requestData = new RefundRequestSnapshotDTO(
                "request", "order", "merchant", "merchant-refund", 100, "CNY", "PROCESSING", 0, 0, 0, OCCURRED_AT, 1);
        var request = envelope(RefundRequestSnapshotDTO.TYPE, "request", requestData);
        var allocationData = new RefundSnapshotEventDTO(
                "refund",
                "request",
                "payment",
                "order",
                "merchant",
                100,
                "CNY",
                RefundState.PROCESSING,
                OCCURRED_AT,
                null,
                1);
        var allocation = envelope(BusinessEventTypes.REFUND_SNAPSHOT, "refund", allocationData);
        var projection = new RefundBusinessEvents.Projection(request, List.of(allocation), null);
        when(realtime.refundRequest(any())).thenAnswer(invocation -> {
            assertTrue(inDeadline.get());
            return ack(invocation.getArgument(0));
        });
        when(realtime.refund(any())).thenAnswer(invocation -> {
            assertTrue(inDeadline.get());
            return ack(invocation.getArgument(0));
        });
        var handler = configuration.projectRefundBusiness(realtime, http, CLOCK);

        handler.handle(task(
                RefundBusinessEvents.PROJECTION_TASK,
                request.deliveryId(),
                JsonUtil.toJson(projection),
                NOW.plusSeconds(30)));

        verify(http, times(1)).withDeadline(eq(BUDGET), any());
        verify(realtime).refundRequest(any());
        verify(realtime).refund(any());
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
            return SuccessResponse.of(ack);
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
                configuration.projectRefundBusiness(realtime, http, CLOCK),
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

    static SuccessResponse<ProjectionAckDTO> ack(EventEnvelope<?> event) {
        return SuccessResponse.of(new ProjectionAckDTO(
                event.deliveryId(),
                event.businessEventId(),
                event.producer(),
                event.aggregateId(),
                event.aggregateVersion(),
                event.aggregateVersion(),
                "APPLIED",
                true));
    }
}
