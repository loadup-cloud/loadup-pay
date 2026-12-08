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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.acquire.client.http.RefundExecutionOutcomeHttpService;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.components.http.HttpServiceResponses;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskHandler;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.payment.app.service.RefundExecutionEvents;
import org.springframework.stereotype.Component;

@Component
public class RefundExecutionOutcomeTaskHandler implements TaskHandler {
    private final RefundExecutionOutcomeHttpService acquire;

    public RefundExecutionOutcomeTaskHandler(RefundExecutionOutcomeHttpService acquire) {
        this.acquire = acquire;
    }

    @Override
    public String taskType() {
        return RefundExecutionEvents.TYPE;
    }

    @Override
    public void handle(TaskExecution task) {
        var data = JsonUtil.fromJson(task.payload(), ChannelRefundExecutionDTO.class);
        if (!task.bizId().equals(data.executionId() + "." + data.version())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        String ack = HttpServiceResponses.requiredData(acquire.accept(data));
        if (!data.refundAllocationId().equals(ack)) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
    }
}
