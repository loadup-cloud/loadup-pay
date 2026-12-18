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
import io.github.loadup.acquire.domain.gateway.AcquireRecoveryRetryGateway;
import io.github.loadup.acquire.domain.model.AcquireRecoveryRetryReceipt;
import io.github.loadup.acquire.infrastructure.converter.AcquireRecoveryRetryStorageConverter;
import io.github.loadup.acquire.infrastructure.dataobject.AcquireRecoveryRetryReceiptDO;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** MyBatis-backed implementation of the acquire recovery retry gateway. */
@Repository
public class AcquireRecoveryRetryGatewayImpl implements AcquireRecoveryRetryGateway {
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final AcquireRecoveryRetryStorageConverter converter;

    public AcquireRecoveryRetryGatewayImpl(
            NamedParameterJdbcTemplate jdbc, AcquireRecoveryRetryStorageConverter converter, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.converter = converter;
    }

    @Override
    public Optional<AcquireRecoveryRetryReceipt> find(String callerScopeHash, String requestKey) {
        var args =
                new MapSqlParameterSource().addValue("caller", callerScopeHash).addValue("key", requestKey);
        var row = jdbc.query("""
            SELECT id, created_at, updated_at, request_key, caller_scope_hash, caller_service_id, request_digest, kind, subject_id, generation, order_id, native_task_id, expected_attempts, expected_next_execute_at, reason, result, accepted_at
            FROM acquire_recovery_retry_receipt WHERE caller_scope_hash = :caller AND request_key = :key
            """, args, BeanPropertyRowMapper.newInstance(AcquireRecoveryRetryReceiptDO.class)).stream()
                .findFirst()
                .orElse(null);
        try {
            return Optional.ofNullable(row).map(converter::toDomain);
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public void insert(AcquireRecoveryRetryReceipt receipt) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new CommonException(INVALID_STATE);
        }
        if (jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
        var row = converter.toDO(receipt);
        var now = LocalDateTime.now(clock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = JdbcInsert.ifAbsent(
                jdbc,
                "uk_acquire_recovery_retry_receipt_caller_scope_hash",
                """
                    INSERT INTO acquire_recovery_retry_receipt (id, created_at, updated_at, request_key, caller_scope_hash, caller_service_id, request_digest, kind, subject_id, generation, order_id, native_task_id, expected_attempts, expected_next_execute_at, reason, result, accepted_at)
                    VALUES (:id, :createdAt, :updatedAt, :requestKey, :callerScopeHash, :callerServiceId, :requestDigest, :kind, :subjectId, :generation, :orderId, :nativeTaskId, :expectedAttempts, :expectedNextExecuteAt, :reason, :result, :acceptedAt)
                    """,
                new BeanPropertySqlParameterSource(row));
        if (count == 0) {
            throw new AcquireWriteConflictException("acquire_recovery_retry_receipt business key already exists");
        }
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }
}
