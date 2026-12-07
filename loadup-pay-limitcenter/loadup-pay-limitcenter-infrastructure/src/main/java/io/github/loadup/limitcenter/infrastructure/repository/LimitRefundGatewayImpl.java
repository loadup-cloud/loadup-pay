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
package io.github.loadup.limitcenter.infrastructure.repository;

import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.INVALID_STATE;
import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.limitcenter.domain.gateway.LimitRefundGateway;
import io.github.loadup.limitcenter.domain.gateway.LimitWriteRaceException;
import io.github.loadup.limitcenter.domain.model.LimitRefundReceipt;
import io.github.loadup.limitcenter.infrastructure.converter.LimitRefundStorageConverter;
import io.github.loadup.limitcenter.infrastructure.dataobject.LimitRefundReceiptDO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** JDBC-backed implementation of the limit refund gateway. */
@Repository
public class LimitRefundGatewayImpl implements LimitRefundGateway {
    private final JdbcClient queries;
    private final NamedParameterJdbcTemplate jdbc;
    private final LimitRefundStorageConverter converter;
    private final Clock clock;

    public LimitRefundGatewayImpl(NamedParameterJdbcTemplate jdbc, LimitRefundStorageConverter converter, Clock clock) {
        this.jdbc = jdbc;
        this.queries = JdbcClient.create(jdbc);

        this.converter = converter;
        this.clock = clock;
    }

    @Override
    public Optional<LimitRefundReceipt> find(String refundId) {
        try {
            return Optional.ofNullable(
                            queries.sql("SELECT * FROM limit_refund_receipt WHERE deleted = FALSE AND refund_id ="
                                            + " :refund_id")
                                    .param("refund_id", refundId)
                                    .query(LimitRefundReceiptDO.class)
                                    .optional()
                                    .orElse(null))
                    .map(converter::toDomain);
        } catch (RuntimeException corrupt) {
            if (corrupt instanceof DataAccessException) {
                throw corrupt;
            }
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public void insert(LimitRefundReceipt value) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
        var row = converter.toDO(value);
        LocalDateTime now = LocalDateTime.now(clock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int inserted = JdbcInsert.ifAbsent(
                jdbc, "uk_limit_refund_receipt_refund", """
                INSERT INTO limit_refund_receipt (id, created_at, updated_at, deleted, caller_service_id,
                    operation_id, payment_id, refund_id, refund_version, business_event_id, refund_evidence_id,
                    request_digest, cumulative_payment_refunded_minor, verified_payment_refunded_minor,
                    verified_payment_refund_version, result, restored_amount_minor, restored_payment_count, accepted_at)
                VALUES (:id, :createdAt, :updatedAt, FALSE, :callerServiceId, :operationId, :paymentId,
                    :refundId, :refundVersion, :businessEventId, :refundEvidenceId, :requestDigest,
                    :cumulativePaymentRefundedMinor, :verifiedPaymentRefundedMinor, :verifiedPaymentRefundVersion,
                    :result, :restoredAmountMinor, :restoredPaymentCount, :acceptedAt)
                """, new BeanPropertySqlParameterSource(row));
        if (inserted == 0) {
            throw new LimitWriteRaceException("Refund receipt business key already exists");
        }
        if (inserted != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }
}
