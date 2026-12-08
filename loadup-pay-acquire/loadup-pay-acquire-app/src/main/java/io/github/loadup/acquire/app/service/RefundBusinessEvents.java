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

import io.github.loadup.acquire.app.port.RefundBusinessStore.Allocation;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.event.BusinessEventTypes;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.RefundFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundSnapshotEventDTO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class RefundBusinessEvents {
    public static final String PROJECTION_TASK = "pay.acquire.refund.project.v1";
    public static final String LIMIT_TASK = "pay.acquire.refund.limit.v1";
    private final TaskTemplate tasks;
    private final IdGenerator ids;
    private final Clock clock;

    public RefundBusinessEvents(TaskTemplate tasks, IdGenerator ids, Clock clock) {
        this.tasks = tasks;
        this.ids = ids;
        this.clock = clock;
    }

    public void publish(
            RefundRequestSnapshotDTO request, List<Allocation> allocations, OrderRefundSummaryEventDTO summary) {
        var requestEvent =
                envelope(RefundRequestSnapshotDTO.TYPE, request.refundRequestId(), request.sourceVersion(), request);
        var allocationEvents = allocations.stream()
                .map(allocation -> envelope(
                        BusinessEventTypes.REFUND_SNAPSHOT,
                        allocation.id(),
                        allocation.version(),
                        allocation.snapshot(request)))
                .toList();
        var summaryEvent = summary == null
                ? null
                : envelope(
                        BusinessEventTypes.ORDER_REFUND_SUMMARY,
                        summary.orderId(),
                        summary.refundSummaryVersion(),
                        summary);
        var delivery = new Projection(requestEvent, allocationEvents, summaryEvent);
        tasks.submit(TaskSubmission.immediate(PROJECTION_TASK, requestEvent.deliveryId(), JsonUtil.toJson(delivery)));
    }

    public void restoreLimit(RefundFinancialEvidence evidence) {
        tasks.submit(TaskSubmission.immediate(LIMIT_TASK, evidence.refundId(), JsonUtil.toJson(evidence)));
    }

    <T> EventEnvelope<T> envelope(String type, String aggregate, long version, T payload) {
        return new EventEnvelope<>(
                ids.generate(),
                ids.generate(),
                "acquire",
                type,
                1,
                aggregate,
                version,
                BusinessTime.external(LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS)),
                payload);
    }

    public record Projection(
            EventEnvelope<RefundRequestSnapshotDTO> request,
            List<EventEnvelope<RefundSnapshotEventDTO>> allocations,
            EventEnvelope<OrderRefundSummaryEventDTO> summary) {}
}
