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

import io.github.loadup.acquire.app.port.RefundBusinessStore.Allocation;
import io.github.loadup.commons.error.CommonException;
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
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class RefundBusinessEvents {
    public static final String REQUEST_TASK = "pay.acquire.refund.project.request.v1";
    public static final String ALLOCATION_TASK = "pay.acquire.refund.project.allocation.v1";
    public static final String SUMMARY_TASK = "pay.acquire.refund.project.summary.v1";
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
        // Each snapshot owns its delivery ID, lease and retry history in the caller's transaction.
        project(
                REQUEST_TASK,
                envelope(RefundRequestSnapshotDTO.TYPE, request.refundRequestId(), request.sourceVersion(), request));
        for (var allocation : allocations) {
            project(
                    ALLOCATION_TASK,
                    envelope(
                            BusinessEventTypes.REFUND_SNAPSHOT,
                            allocation.id(),
                            allocation.version(),
                            allocation.snapshot(request)));
        }
        publishSummary(summary);
    }

    void publishSummary(OrderRefundSummaryEventDTO summary) {
        if (summary != null) {
            project(
                    SUMMARY_TASK,
                    envelope(
                            BusinessEventTypes.ORDER_REFUND_SUMMARY,
                            summary.orderId(),
                            summary.refundSummaryVersion(),
                            summary));
        }
    }

    private void project(String type, EventEnvelope<?> event) {
        String payload = JsonUtil.toJson(event);
        if (payload == null) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        tasks.submit(TaskSubmission.immediate(type, event.deliveryId(), payload));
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
}
