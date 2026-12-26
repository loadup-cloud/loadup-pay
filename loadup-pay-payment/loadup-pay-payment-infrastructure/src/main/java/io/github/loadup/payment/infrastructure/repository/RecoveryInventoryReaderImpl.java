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
package io.github.loadup.payment.infrastructure.repository;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.task.TaskProperties;
import io.github.loadup.payment.app.model.RecoveryInventoryCell;
import io.github.loadup.payment.app.model.RecoveryTaskFailureCell;
import io.github.loadup.payment.app.port.RecoveryInventoryReader;
import io.github.loadup.payment.infrastructure.converter.RecoveryInventoryConverter;
import io.github.loadup.payment.infrastructure.model.RecoveryInventoryAggregate;
import io.github.loadup.payment.infrastructure.model.RecoveryTaskFailureAggregate;
import java.util.List;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** MyBatis-backed implementation of the recovery inventory reader. */
@Repository
public class RecoveryInventoryReaderImpl implements RecoveryInventoryReader {
    private final NamedParameterJdbcTemplate jdbc;
    private final RecoveryInventoryConverter converter;
    private final String taskTable;

    public RecoveryInventoryReaderImpl(
            NamedParameterJdbcTemplate jdbc, RecoveryInventoryConverter converter, TaskProperties properties) {
        properties.validate();
        this.jdbc = jdbc;
        this.converter = converter;
        this.taskTable = properties.getTablePrefix() + "task";
    }

    @Override
    public List<RecoveryInventoryCell> read() {
        requireSnapshot();
        var args = new MapSqlParameterSource();
        var mapper = BeanPropertyRowMapper.newInstance(RecoveryInventoryAggregate.class);
        var collection = jdbc.query("""
            SELECT COUNT(id) AS row_count, SUM(amount_minor) AS amount_minor, MIN(first_unknown_at) AS oldest_at
            FROM payment_order WHERE state = 'UNKNOWN'
            """, args, mapper);
        var closing = jdbc.query("""
            SELECT COUNT(id) AS row_count, SUM(amount_minor) AS amount_minor, MIN(first_unknown_at) AS oldest_at
            FROM payment_order WHERE state = 'CLOSING'
            """, args, mapper);
        var refund = jdbc.query("""
            SELECT COUNT(id) AS row_count, SUM(amount_minor) AS amount_minor, MIN(submission_started_at) AS oldest_at
            FROM payment_refund_order WHERE state IN ('UNKNOWN', 'PROCESSING')
            """, args, mapper);
        return List.of(
                cell(RecoveryInventoryCell.Kind.PAYMENT, collection),
                cell(RecoveryInventoryCell.Kind.REFUND, refund),
                cell(RecoveryInventoryCell.Kind.PAYMENT_CLOSING, closing));
    }

    @Override
    public List<RecoveryTaskFailureCell> readTaskFailures() {
        requireSnapshot();
        var args = new MapSqlParameterSource();
        var mapper = BeanPropertyRowMapper.newInstance(RecoveryTaskFailureAggregate.class);
        var collection = jdbc.query("""
            SELECT COUNT(t.id) AS failed_count, MIN(t.updated_at) AS oldest_at
            FROM %s t
            JOIN payment_recovery_cursor c ON c.id = regexp_replace(t.biz_id, '[.][^.]*$', '')
                    AND t.biz_id = CONCAT(c.id, '.', c.generation)
            JOIN payment_order b ON b.id = c.id
            WHERE t.status = 'FAILED' AND t.task_type IN ('pay.payment.collection.progress', 'pay.payment.collection.initial')
              AND c.completed = FALSE AND b.state NOT IN ('SUCCEEDED', 'FAILED', 'CLOSED')
            """.formatted(taskTable), args, mapper);
        var refund = jdbc.query("""
            SELECT COUNT(t.id) AS failed_count, MIN(t.updated_at) AS oldest_at
            FROM %s t
            JOIN payment_refund_recovery_cursor c ON c.id = regexp_replace(t.biz_id, '[.][^.]*$', '')
                    AND t.biz_id = CONCAT(c.id, '.', c.generation)
            JOIN payment_refund_order b ON b.id = c.id
            WHERE t.status = 'FAILED' AND t.task_type = 'pay.payment.refund.progress'
              AND c.completed = FALSE AND b.state NOT IN ('SUCCEEDED', 'FAILED')
            """.formatted(taskTable), args, mapper);
        var integrity = jdbc.query("""
            SELECT COUNT(*) AS failed_count, MIN(updated_at) AS oldest_at FROM (
                SELECT t.updated_at FROM %1$s t
                LEFT JOIN payment_recovery_cursor c ON c.id = regexp_replace(t.biz_id, '[.][^.]*$', '')
                LEFT JOIN payment_order b ON b.id = c.id
                WHERE t.status = 'FAILED' AND t.task_type IN ('pay.payment.collection.progress', 'pay.payment.collection.initial')
                  AND (b.id IS NULL OR c.completed AND b.state NOT IN ('SUCCEEDED', 'FAILED', 'CLOSED'))
                UNION ALL
                SELECT t.updated_at FROM %1$s t
                LEFT JOIN payment_refund_recovery_cursor c ON c.id = regexp_replace(t.biz_id, '[.][^.]*$', '')
                LEFT JOIN payment_refund_order b ON b.id = c.id
                WHERE t.status = 'FAILED' AND t.task_type = 'pay.payment.refund.progress'
                  AND (b.id IS NULL OR c.completed AND b.state NOT IN ('SUCCEEDED', 'FAILED'))
            ) invalid_tasks
            """.formatted(taskTable), args, mapper);
        var delivery = jdbc.query("""
            SELECT COUNT(id) AS failed_count, MIN(updated_at) AS oldest_at
            FROM %s WHERE status = 'FAILED' AND task_type IN (
                'pay.payment.outcome.acquire.v1',
                'pay.payment.refund.execution.acquire.v1',
                'pay.payment.outcome.limit.v1',
                'pay.payment.snapshot.realtime.v1',
                'pay.payment.outcome.risk.v1')
            """.formatted(taskTable), args, mapper);
        return List.of(
                failureCell(RecoveryTaskFailureCell.Kind.COLLECTION, collection),
                failureCell(RecoveryTaskFailureCell.Kind.REFUND, refund),
                failureCell(RecoveryTaskFailureCell.Kind.DELIVERY, delivery),
                failureCell(RecoveryTaskFailureCell.Kind.INTEGRITY, integrity));
    }

    private void requireSnapshot() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_REPEATABLE_READ)
                        .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                || jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
    }

    private RecoveryTaskFailureCell failureCell(
            RecoveryTaskFailureCell.Kind kind, List<RecoveryTaskFailureAggregate> rows) {
        try {
            if (rows == null || rows.size() != 1 || rows.getFirst().getFailedCount() == null) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var row = rows.getFirst();
            return new RecoveryTaskFailureCell(kind, row.getFailedCount(), row.getOldestAt());
        } catch (CommonException failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    private RecoveryInventoryCell cell(RecoveryInventoryCell.Kind kind, List<RecoveryInventoryAggregate> rows) {
        try {
            if (rows == null || rows.size() != 1 || rows.getFirst().getRowCount() == null) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return converter.toCell(kind, rows.getFirst());
        } catch (CommonException failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }
}
