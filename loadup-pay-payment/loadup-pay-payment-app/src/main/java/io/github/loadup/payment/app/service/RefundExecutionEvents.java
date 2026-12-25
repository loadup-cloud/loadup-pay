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
package io.github.loadup.payment.app.service;

import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import org.springframework.stereotype.Component;

@Component
public class RefundExecutionEvents {
    public static final String TYPE = PaymentDeliveryRoutes.REFUND_ACQUIRE;
    private final TaskTemplate tasks;

    public RefundExecutionEvents(TaskTemplate tasks) {
        this.tasks = tasks;
    }

    public void publish(ChannelRefundExecutionDTO event) {
        tasks.submit(
                TaskSubmission.immediate(TYPE, event.executionId() + "." + event.version(), JsonUtil.toJson(event)));
    }
}
