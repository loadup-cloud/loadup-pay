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
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import java.util.Map;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Samples active limit reservations so quota holds are visible without scraping the database. */
@Component
public class LimitReservationInventoryTask implements ScheduledTask {
    public static final String PREFIX = "loadup.limitcenter.reservation";
    private static final Logger LOGGER = LoggerFactory.getLogger(LimitReservationInventoryTask.class);
    private static final Map<String, Backlog> EMPTY = Map.of(
            "reserved", Backlog.EMPTY,
            "executing", Backlog.EMPTY);
    private final JdbcTemplate jdbc;
    private volatile Map<String, Backlog> backlog = EMPTY;

    public LimitReservationInventoryTask(DataSource source, ObjectProvider<MeterRegistry> registries) {
        this.jdbc = new JdbcTemplate(source);
        var registry = registries.getIfAvailable();
        if (registry == null) {
            return;
        }
        for (var state : EMPTY.keySet()) {
            Gauge.builder(
                            PREFIX + ".active.count",
                            this,
                            value -> value.backlog.get(state).count())
                    .tag("state", state)
                    .register(registry);
            Gauge.builder(
                            PREFIX + ".active.oldest.age",
                            this,
                            value -> value.backlog.get(state).oldestAgeSeconds())
                    .tag("state", state)
                    .baseUnit("seconds")
                    .register(registry);
        }
    }

    @Override
    public String name() {
        return "pay.limitcenter.reservation.inventory";
    }

    @Override
    public void execute() {
        try {
            var sampled = new java.util.HashMap<String, Backlog>();
            for (var entry : EMPTY.entrySet()) {
                sampled.put(entry.getKey(), entry.getValue());
            }
            jdbc.query("""
                    SELECT state, COUNT(*) AS active_count,
                        COALESCE(CAST(EXTRACT(EPOCH FROM (clock_timestamp()::timestamp - MIN(initiated_at))) AS BIGINT), 0) AS oldest_age
                    FROM limit_reservation
                    WHERE deleted = FALSE AND state IN ('RESERVED', 'EXECUTING')
                    GROUP BY state
                    """, result -> {
                var state = result.getString("state").toLowerCase(Locale.ROOT);
                sampled.put(
                        state, new Backlog(result.getLong("active_count"), Math.max(0, result.getLong("oldest_age"))));
            });
            backlog = Map.copyOf(sampled);
        } catch (RuntimeException failure) {
            LOGGER.warn("Could not sample limit reservation inventory", failure);
        }
    }

    record Backlog(long count, long oldestAgeSeconds) {
        static final Backlog EMPTY = new Backlog(0, 0);
    }
}
