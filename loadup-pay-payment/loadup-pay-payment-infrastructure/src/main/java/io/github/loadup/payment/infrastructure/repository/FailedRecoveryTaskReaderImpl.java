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
package io.github.loadup.payment.infrastructure.repository;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskProperties;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.payment.app.dispatch.PaymentDeliveryRoutes;
import io.github.loadup.payment.app.model.PaymentRecoveryInspection;
import io.github.loadup.payment.app.port.FailedRecoveryTaskReader;
import io.github.loadup.payment.app.service.PaymentRecoveryService;
import io.github.loadup.payment.app.service.RefundRecoveryService;
import io.github.loadup.payment.client.enums.PaymentRecoveryKind;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** MyBatis-backed implementation of the failed recovery task reader. */
@Repository
public class FailedRecoveryTaskReaderImpl implements FailedRecoveryTaskReader {
    private static final String QUERY = """
        SELECT c.id AS subject_id, c.generation, c.due_at, b.order_id, t.id AS task_id, t.biz_id, t.task_type,
               t.attempts, t.max_attempts, t.next_execute_at
        FROM %s t
        %s
        WHERE t.task_type IN (:types) AND t.status = 'FAILED' AND c.completed = FALSE
        """;

    private final NamedParameterJdbcTemplate jdbc;
    private final String taskTable;

    public FailedRecoveryTaskReaderImpl(NamedParameterJdbcTemplate jdbc, TaskProperties properties) {
        properties.validate();
        this.jdbc = jdbc;
        // Payment owns the Task schema snapshot and uses the same validated prefix as Task.
        this.taskTable = properties.getTablePrefix() + "task";
    }

    @Override
    public List<PaymentRecoveryInspection> find(
            PaymentRecoveryKind kind, String afterTaskId, int limit, LocalDateTime now) {
        requireTransaction(true);
        if (kind.isDelivery()) {
            return deliveries(kind, afterTaskId, limit, now);
        }
        var source = switch (kind) {
            case COLLECTION -> """
                JOIN payment_recovery_cursor c ON c.id = regexp_replace(t.biz_id, '[.][^.]*$', '')
                    AND t.biz_id = CONCAT(c.id, '.', c.generation)
                JOIN payment_order b ON b.id = c.id
                """;
            case REFUND_CHILD -> """
                JOIN payment_refund_recovery_cursor c ON c.id = regexp_replace(t.biz_id, '[.][^.]*$', '')
                    AND t.biz_id = CONCAT(c.id, '.', c.generation)
                JOIN payment_refund_order b ON b.id = c.id
                """;
            default -> throw new CommonException(INVALID_STATE);
        };
        var active = switch (kind) {
            case COLLECTION -> " AND b.state NOT IN ('SUCCEEDED', 'FAILED', 'CLOSED')";
            case REFUND_CHILD -> " AND b.state NOT IN ('SUCCEEDED', 'FAILED')";
            default -> throw new CommonException(INVALID_STATE);
        };
        var types = kind == PaymentRecoveryKind.COLLECTION
                ? List.of(PaymentRecoveryService.TYPE, PaymentRecoveryService.INITIAL_TYPE)
                : List.of(RefundRecoveryService.TYPE);
        var params = new MapSqlParameterSource().addValue("types", types).addValue("limit", limit);
        String cursor = "";
        if (afterTaskId != null) {
            cursor = " AND t.id > :afterTaskId";
            params.addValue("afterTaskId", afterTaskId);
        }
        return jdbc.query(
                QUERY.formatted(taskTable, source) + active + cursor + " ORDER BY t.id LIMIT :limit",
                params,
                (rs, row) -> {
                    var next = rs.getObject("next_execute_at", LocalDateTime.class);
                    var due = rs.getObject("due_at", LocalDateTime.class);
                    if (next == null || next.isBefore(due)) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    var task = new TaskExecution(
                            rs.getString("task_id"),
                            rs.getString("task_type"),
                            rs.getString("biz_id"),
                            next,
                            TaskStatus.FAILED,
                            rs.getInt("attempts"),
                            rs.getInt("max_attempts"),
                            null,
                            null);
                    return new PaymentRecoveryInspection(
                            kind,
                            rs.getString("subject_id"),
                            rs.getLong("generation"),
                            rs.getString("order_id"),
                            task,
                            true,
                            !now.isBefore(next));
                });
    }

    @Override
    public boolean lockDelivery(PaymentRecoveryKind kind, String nativeTaskId) {
        requireTransaction(false);
        var params = new MapSqlParameterSource()
                .addValue("id", nativeTaskId)
                .addValue("routes", PaymentDeliveryRoutes.replayRoutes(kind));
        return !jdbc.queryForList(
                        "SELECT id FROM " + taskTable + " WHERE id = :id AND task_type IN (:routes) FOR UPDATE",
                        params,
                        String.class)
                .isEmpty();
    }

    private List<PaymentRecoveryInspection> deliveries(
            PaymentRecoveryKind kind, String afterTaskId, int limit, LocalDateTime now) {
        var params = new MapSqlParameterSource()
                .addValue("routes", PaymentDeliveryRoutes.replayRoutes(kind))
                .addValue("limit", limit);
        String cursor = "";
        if (afterTaskId != null) {
            cursor = " AND id > :afterTaskId";
            params.addValue("afterTaskId", afterTaskId);
        }
        return jdbc.query("""
                SELECT id, task_type, biz_id, next_execute_at, attempts, max_attempts
                FROM %s WHERE status = 'FAILED' AND task_type IN (:routes)
                """.formatted(taskTable) + cursor + " ORDER BY id LIMIT :limit", params, (rs, row) -> {
            var next = rs.getObject("next_execute_at", LocalDateTime.class);
            var task = new TaskExecution(
                    rs.getString("id"),
                    rs.getString("task_type"),
                    rs.getString("biz_id"),
                    next,
                    TaskStatus.FAILED,
                    rs.getInt("attempts"),
                    rs.getInt("max_attempts"),
                    null,
                    null);
            return new PaymentRecoveryInspection(kind, task.id(), 0, null, task, true, !now.isBefore(next));
        });
    }

    private void requireTransaction(boolean readOnly) {
        var dataSource = jdbc.getJdbcTemplate().getDataSource();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly() != readOnly
                || dataSource == null
                || !TransactionSynchronizationManager.hasResource(dataSource)) {
            throw new CommonException(INVALID_STATE);
        }
    }
}
