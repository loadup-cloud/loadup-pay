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
package io.github.loadup.limitcenter;

import io.github.loadup.components.scheduler.ScheduledTask;
import io.github.loadup.limitcenter.app.service.LimitExecutionService;
import io.github.loadup.limitcenter.domain.gateway.MerchantLimitGateway;
import io.github.loadup.limitcenter.domain.gateway.MerchantLimitGateway.ExpiryCandidate;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Scheduled task that expires limit reservations past their deadline. */
@Component
public class LimitReservationExpiryTask implements ScheduledTask {
    private static final Logger LOGGER = LoggerFactory.getLogger(LimitReservationExpiryTask.class);
    private static final int BATCH_SIZE = 100;
    private final MerchantLimitGateway reservations;
    private final LimitExecutionService execution;
    private final Clock clock;
    private ExpiryCandidate cursor;

    public LimitReservationExpiryTask(MerchantLimitGateway reservations, LimitExecutionService execution, Clock clock) {
        this.reservations = reservations;
        this.execution = execution;
        this.clock = clock;
    }

    @Override
    public String name() {
        return "pay.limitcenter.reservation.expiry";
    }

    @Override
    public synchronized void execute() {
        var cutoff = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        var batch = reservations.dueReservations(cutoff, cursor, BATCH_SIZE);
        for (var candidate : batch) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            try {
                execution.expireDue(candidate.operationId(), cutoff);
            } catch (RuntimeException failure) {
                LOGGER.warn("Could not expire limit operation {}", candidate.operationId(), failure);
            }
            cursor = candidate;
        }
        if (batch.size() < BATCH_SIZE) {
            cursor = null;
        }
    }
}
