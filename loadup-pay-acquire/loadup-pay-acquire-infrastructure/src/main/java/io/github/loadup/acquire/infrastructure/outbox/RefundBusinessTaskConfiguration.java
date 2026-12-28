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
package io.github.loadup.acquire.infrastructure.outbox;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.acquire.app.service.RefundBusinessEvents;
import io.github.loadup.acquire.app.service.RefundBusinessService;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskHandler;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.RefundFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundSnapshotEventDTO;
import io.github.loadup.limitcenter.client.command.LimitRefundRestoreCommand;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.payment.client.command.RefundExecutionCommand;
import io.github.loadup.payment.client.http.RefundExecutionHttpService;
import io.github.loadup.realtime.client.dto.ProjectionAckDTO;
import io.github.loadup.realtime.client.http.RealtimeHttpService;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.type.TypeReference;

@Configuration(proxyBeanMethods = false)
class RefundBusinessTaskConfiguration {
    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);

    @Bean
    TaskHandler dispatchRefundAllocation(
            RefundExecutionHttpService payment, RefundBusinessService refunds, HttpTemplate http, Clock clock) {
        return new Handler(RefundBusinessService.DISPATCH_TASK, http, clock, task -> {
            var command = JsonUtil.fromJson(task.payload(), RefundExecutionCommand.class);
            if (!task.bizId().equals(command.refundAllocationId())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            if (refunds.skipDispatch(command)) {
                return;
            }
            var response =
                    ServiceInvoker.unwrap(payment.accept(command), RemoteErrorMapper.none(), DEPENDENCY_UNAVAILABLE);
            if (!command.refundAllocationId().equals(response.refundAllocationId())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            refunds.converge(response);
        });
    }

    @Bean
    TaskHandler projectRefundRequest(RealtimeHttpService realtime, HttpTemplate http, Clock clock) {
        var type = new TypeReference<EventEnvelope<RefundRequestSnapshotDTO>>() {};
        return new Handler(RefundBusinessEvents.REQUEST_TASK, http, clock, task -> {
            var event = projection(task, type);
            event.data().requireEnvelope(event);
            requireAck(
                    event,
                    ServiceInvoker.unwrap(
                            realtime.refundRequest(event), RemoteErrorMapper.none(), DEPENDENCY_UNAVAILABLE));
        });
    }

    @Bean
    TaskHandler projectRefundAllocation(RealtimeHttpService realtime, HttpTemplate http, Clock clock) {
        var type = new TypeReference<EventEnvelope<RefundSnapshotEventDTO>>() {};
        return new Handler(RefundBusinessEvents.ALLOCATION_TASK, http, clock, task -> {
            var event = projection(task, type);
            event.data().requireEnvelope(event);
            requireAck(
                    event,
                    ServiceInvoker.unwrap(realtime.refund(event), RemoteErrorMapper.none(), DEPENDENCY_UNAVAILABLE));
        });
    }

    @Bean
    TaskHandler projectRefundSummary(RealtimeHttpService realtime, HttpTemplate http, Clock clock) {
        var type = new TypeReference<EventEnvelope<OrderRefundSummaryEventDTO>>() {};
        return new Handler(RefundBusinessEvents.SUMMARY_TASK, http, clock, task -> {
            var event = projection(task, type);
            event.data().requireEnvelope(event);
            requireAck(
                    event,
                    ServiceInvoker.unwrap(
                            realtime.refundSummary(event), RemoteErrorMapper.none(), DEPENDENCY_UNAVAILABLE));
        });
    }

    private static <T> EventEnvelope<T> projection(TaskExecution task, TypeReference<EventEnvelope<T>> type) {
        var event = JsonUtil.fromJson(task.payload(), type);
        if (event == null || !event.deliveryId().equals(task.bizId())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return event;
    }

    @Bean
    TaskHandler restoreRefundLimit(LimitCenterHttpService limitcenter, HttpTemplate http, Clock clock) {
        return new Handler(RefundBusinessEvents.LIMIT_TASK, http, clock, task -> {
            var evidence = JsonUtil.fromJson(task.payload(), RefundFinancialEvidence.class);
            if (!task.bizId().equals(evidence.refundId())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var payment = evidence.payment();
            var command = new LimitRefundRestoreCommand(
                    payment.operationId(),
                    payment.paymentId(),
                    evidence.refundId(),
                    evidence.refundVersion(),
                    evidence.refundEvidenceId(),
                    evidence.amountMinor(),
                    evidence.cumulativePaymentRefundedMinor(),
                    payment.currency(),
                    evidence.refundEvidenceId(),
                    evidence);
            var ack = ServiceInvoker.unwrap(
                    limitcenter.restoreRefund(command), RemoteErrorMapper.none(), DEPENDENCY_UNAVAILABLE);
            if (!command.operationId().equals(ack.operationId())
                    || !command.paymentId().equals(ack.paymentId())
                    || !command.refundId().equals(ack.refundId())
                    || command.refundVersion() != ack.refundVersion()
                    || !command.businessEventId().equals(ack.businessEventId())
                    || !command.refundEvidenceId().equals(ack.refundEvidenceId())
                    || command.cumulativePaymentRefundedMinor() != ack.cumulativePaymentRefundedMinor()
                    || ack.verifiedPaymentRefundVersion() < evidence.paymentRefundVersion()) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
        });
    }

    private static void requireAck(EventEnvelope<?> event, ProjectionAckDTO ack) {
        if (ack == null
                || !ack.accepted()
                || !event.deliveryId().equals(ack.deliveryId())
                || !event.businessEventId().equals(ack.businessEventId())
                || !event.producer().equals(ack.producer())
                || !event.aggregateId().equals(ack.aggregateId())
                || event.aggregateVersion() != ack.sourceVersion()
                || ack.sourceVersion() > ack.projectedVersion()
                || ack.disposition() == null
                || !Set.of("APPLIED", "DUPLICATE", "STALE").contains(ack.disposition())) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
    }

    private record Handler(String taskType, HttpTemplate http, Clock clock, Consumer<TaskExecution> action)
            implements TaskHandler {
        @Override
        public void handle(TaskExecution event) {
            if (event == null || event.leaseUntil() == null) {
                throw new CommonException(INVALID_STATE);
            }
            if (!taskType.equals(event.taskType())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var now = LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
            var remainingLease = Duration.between(now, event.leaseUntil());
            if (remainingLease.compareTo(LEASE_COMMIT_RESERVE) <= 0) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
            http.withDeadline(remainingLease.minus(LEASE_COMMIT_RESERVE), () -> {
                action.accept(event);
                return null;
            });
        }
    }
}
