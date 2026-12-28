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
package io.github.loadup.payment.infrastructure.task;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.acquire.client.http.RefundExecutionOutcomeHttpService;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskHandler;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.payment.app.service.RefundExecutionEvents;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

@Component
public class RefundExecutionOutcomeTaskHandler implements TaskHandler {
    private static final Duration LEASE_COMMIT_RESERVE = Duration.ofMillis(250);
    private final RefundExecutionOutcomeHttpService acquire;
    private final HttpTemplate http;
    private final Clock clock;

    public RefundExecutionOutcomeTaskHandler(
            RefundExecutionOutcomeHttpService acquire, HttpTemplate http, Clock clock) {
        this.acquire = acquire;
        this.http = http;
        this.clock = clock;
    }

    @Override
    public String taskType() {
        return RefundExecutionEvents.TYPE;
    }

    @Override
    public void handle(TaskExecution task) {
        if (task == null || task.leaseUntil() == null) {
            throw new CommonException(INVALID_STATE);
        }
        var now = LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), clock.getZone());
        var remainingLease = Duration.between(now, task.leaseUntil());
        if (remainingLease.compareTo(LEASE_COMMIT_RESERVE) <= 0) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        http.withDeadline(remainingLease.minus(LEASE_COMMIT_RESERVE), () -> {
            deliver(task);
            return null;
        });
    }

    private void deliver(TaskExecution task) {
        var data = JsonUtil.fromJson(task.payload(), ChannelRefundExecutionDTO.class);
        if (!task.bizId().equals(data.executionId() + "." + data.version())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        String ack = ServiceInvoker.unwrap(acquire.accept(data), RemoteErrorMapper.none(), DEPENDENCY_UNAVAILABLE);
        if (!data.refundAllocationId().equals(ack)) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
    }
}
