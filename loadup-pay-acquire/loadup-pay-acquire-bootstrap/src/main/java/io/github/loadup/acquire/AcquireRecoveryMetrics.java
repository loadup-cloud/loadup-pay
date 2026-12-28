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
package io.github.loadup.acquire;

import io.github.loadup.components.task.TaskProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sample current continuations in one PostgreSQL snapshot, outside the scrape path. */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "management.prometheus.metrics.export.enabled", havingValue = "true")
class AcquireRecoveryMetrics {
    private final JdbcTemplate jdbc;
    private final String sql;
    private final MeterRegistry registry;
    private final Map<String, AtomicLong> counts = new ConcurrentHashMap<>();
    private final AtomicLong sampled = new AtomicLong();

    AcquireRecoveryMetrics(JdbcTemplate jdbc, TaskProperties properties, MeterRegistry registry) {
        properties.validate();
        this.jdbc = jdbc;
        this.registry = registry;
        registry.gauge("loadup.acquire.recovery.sample.timestamp", sampled);
        sql = """
            SELECT 'held' AS kind, count(*) AS total FROM acquire_order_payment_allocation WHERE state='HELD' AND created_at < CURRENT_TIMESTAMP - INTERVAL '30 minutes'
            UNION ALL
            SELECT 'closing' AS kind, count(*) AS total FROM acquire_order o JOIN acquire_order_close_intent c ON c.order_id=o.id WHERE o.state='CLOSING' AND c.requested_at < CURRENT_TIMESTAMP - INTERVAL '30 minutes'
            UNION ALL
            SELECT 'overdue' AS kind, count(*) AS total FROM acquire_order o JOIN %1$s t ON t.biz_id=concat(o.id,'.',o.deadline_version)
             WHERE t.task_type='pay.acquire.order.deadline' AND o.state IN ('INIT','PENDING')
             AND o.order_due_at < CURRENT_TIMESTAMP - INTERVAL '5 minutes' AND t.status IN ('RUNNING','PENDING')
            UNION ALL
            SELECT 'notification_unsent' AS kind, count(*) AS total FROM acquire_merchant_notification_delivery WHERE attempt_count=0 AND expires_at <= CURRENT_TIMESTAMP
             AND state IN ('INIT','PENDING','EXHAUSTED')
            UNION ALL
            SELECT 'notification_exhausted' AS kind, count(*) AS total FROM acquire_merchant_notification_delivery WHERE state='EXHAUSTED'
            UNION ALL
            SELECT 'notification_failed' AS kind, count(*) AS total FROM %1$s t JOIN acquire_merchant_notification_delivery d ON t.biz_id=concat(d.id,':',d.row_version)
             WHERE t.task_type='pay.acquire.merchant-notification' AND t.status='FAILED' AND d.state IN ('INIT','PENDING')
            UNION ALL
            SELECT 'allocation_failed' AS kind, count(*) AS total FROM %1$s t JOIN acquire_allocation_recovery_cursor c ON t.biz_id=concat(c.id,'.',c.generation)
             JOIN acquire_order_payment_allocation a ON a.payment_id=c.id
             WHERE t.task_type='pay.acquire.payment.intent.progress' AND t.status='FAILED' AND NOT c.completed AND a.state='HELD'
            UNION ALL
            SELECT 'deadline_failed' AS kind, count(*) AS total FROM %1$s t JOIN acquire_order o ON t.biz_id=concat(o.id,'.',o.deadline_version)
             WHERE t.task_type='pay.acquire.order.deadline' AND t.status='FAILED' AND o.state IN ('INIT','PENDING')
            UNION ALL
            SELECT 'close_failed' AS kind, count(*) AS total FROM %1$s t JOIN acquire_order_close_intent c ON t.biz_id=concat(c.order_id,'.',c.row_version)
             JOIN acquire_order o ON o.id=c.order_id
             WHERE t.task_type='pay.acquire.order.close.progress' AND t.status='FAILED' AND o.state='CLOSING'
            """.formatted(properties.getTablePrefix() + "task");
    }

    @Scheduled(fixedDelay = 30000)
    void sample() {
        jdbc.query(sql, rs -> {
            String kind = rs.getString("kind");
            counts.computeIfAbsent(
                            kind,
                            key -> registry.gauge(
                                    "loadup.acquire.recovery.count", Tags.of("kind", key), new AtomicLong()))
                    .set(rs.getLong("total"));
        });
        sampled.set(System.currentTimeMillis() / 1000);
    }
}
