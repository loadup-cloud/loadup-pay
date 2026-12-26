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

import io.github.loadup.components.task.GuardedTaskHandler;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskLeaseGuard;
import io.github.loadup.payment.app.service.PaymentRecoveryService;
import io.github.loadup.payment.app.service.RecoveryExecutionMetrics;
import org.springframework.stereotype.Component;

/** Isolate first submissions from the backlog of scheduled queries. */
@Component
public class PaymentInitialTaskHandler implements GuardedTaskHandler {
    private final PaymentRecoveryService recovery;
    private final RecoveryExecutionMetrics metrics;

    public PaymentInitialTaskHandler(PaymentRecoveryService recovery, RecoveryExecutionMetrics metrics) {
        this.recovery = recovery;
        this.metrics = metrics;
    }

    @Override
    public String taskType() {
        return PaymentRecoveryService.INITIAL_TYPE;
    }

    @Override
    public boolean supportsConcurrentExecution() {
        return true;
    }

    @Override
    public void handle(TaskExecution task, TaskLeaseGuard guard) {
        metrics.observe(RecoveryExecutionMetrics.Kind.PAYMENT, () -> recovery.handle(task, guard));
    }
}
