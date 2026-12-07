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
package io.github.loadup.acquire.infrastructure.repository;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.acquire.app.port.AcquireWriteConflictException;
import io.github.loadup.acquire.domain.gateway.OrderExtensionGateway;
import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.OrderExtensionReceipt;
import io.github.loadup.acquire.infrastructure.converter.OrderExtensionStorageConverter;
import io.github.loadup.acquire.infrastructure.dataobject.AcquireOrderDO;
import io.github.loadup.acquire.infrastructure.dataobject.OrderExtensionReceiptDO;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** MyBatis-backed implementation of the order extension gateway. */
@Repository
public class OrderExtensionGatewayImpl implements OrderExtensionGateway {
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final OrderExtensionStorageConverter converter;

    public OrderExtensionGatewayImpl(
            NamedParameterJdbcTemplate jdbc, OrderExtensionStorageConverter converter, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.converter = converter;
    }

    @Override
    public Optional<OrderExtensionReceipt> findReceipt(String orderId, String requestKey) {
        var args = new MapSqlParameterSource().addValue("order", orderId).addValue("key", requestKey);
        var row = jdbc.query("""
            SELECT id, created_at, updated_at, order_id, caller_scope_hash, request_key, request_digest,
                   original_due_at, previous_due_at, requested_due_at, expected_order_version, deadline_version, applied_at
            FROM order_extension_receipt WHERE order_id = :order AND request_key = :key AND deleted = FALSE
            """, args, BeanPropertyRowMapper.newInstance(OrderExtensionReceiptDO.class)).stream()
                .findFirst()
                .orElse(null);
        if (row == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(converter.toReceipt(row));
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public long deadlineVersion(AcquireOrder order) {
        requireTransaction();
        var args = new MapSqlParameterSource().addValue("id", order.id());
        var row = jdbc.query("""
            SELECT id, deadline_version, row_version, order_due_at FROM acquire_order
            WHERE id = :id AND deleted = FALSE
            """, args, BeanPropertyRowMapper.newInstance(AcquireOrderDO.class)).stream()
                .findFirst()
                .orElse(null);
        if (row == null
                || row.getDeadlineVersion() == null
                || row.getDeadlineVersion() < 1
                || row.getRowVersion() == null
                || row.getRowVersion() != order.version()
                || !order.orderDueAt().equals(row.getOrderDueAt())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return row.getDeadlineVersion();
    }

    @Override
    public void extend(AcquireOrder updated, OrderExtensionReceipt receipt) {
        requireTransaction();
        if (!updated.id().equals(receipt.orderId())
                || !updated.orderDueAt().equals(receipt.requestedDueAt())
                || updated.version() != Math.incrementExact(receipt.expectedOrderVersion())
                || !(updated.state() == AcquireOrderState.INIT || updated.state() == AcquireOrderState.PENDING)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var patch = converter.toDeadlinePatch(updated, receipt.deadlineVersion());
        var args = new MapSqlParameterSource()
                .addValue("id", updated.id())
                .addValue("expectedVersion", receipt.expectedOrderVersion())
                .addValue("previousDeadlineVersion", receipt.deadlineVersion() - 1)
                .addValue("previousDue", receipt.previousDueAt())
                .addValue("due", patch.getOrderDueAt())
                .addValue("version", patch.getRowVersion())
                .addValue("deadlineVersion", patch.getDeadlineVersion())
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE acquire_order SET order_due_at = :due, row_version = :version, deadline_version = :deadlineVersion, updated_at = :updated
            WHERE id = :id AND deleted = FALSE AND row_version = :expectedVersion
                AND deadline_version = :previousDeadlineVersion AND order_due_at = :previousDue AND state IN ('INIT', 'PENDING')
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
        var row = converter.toDO(receipt);
        var now = LocalDateTime.now(clock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count =
                JdbcInsert.ifAbsent(jdbc, "uk_order_extension_request", """
                    INSERT INTO order_extension_receipt (id, created_at, updated_at, deleted, order_id, caller_scope_hash,
                        request_key, request_digest, original_due_at, previous_due_at, requested_due_at, expected_order_version, deadline_version, applied_at)
                    VALUES (:id, :createdAt, :updatedAt, FALSE, :orderId, :callerScopeHash, :requestKey, :requestDigest,
                        :originalDueAt, :previousDueAt, :requestedDueAt, :expectedOrderVersion, :deadlineVersion, :appliedAt)
                    """, new BeanPropertySqlParameterSource(row));
        if (count == 0) {
            throw new AcquireWriteConflictException("Order extension request already exists");
        }
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    private void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
    }
}
