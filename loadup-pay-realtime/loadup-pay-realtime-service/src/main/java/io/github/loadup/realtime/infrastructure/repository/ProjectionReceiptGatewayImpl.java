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
package io.github.loadup.realtime.infrastructure.repository;

import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.INVALID_STATE;
import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.realtime.domain.gateway.ProjectionReceiptGateway;
import io.github.loadup.realtime.domain.gateway.ProjectionWriteRaceException;
import io.github.loadup.realtime.domain.model.ProjectionReceipt;
import io.github.loadup.realtime.infrastructure.converter.TradeStorageConverter;
import io.github.loadup.realtime.infrastructure.dataobject.ProjectionReceiptDO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** JDBC-backed implementation of the projection receipt gateway. */
@Repository
public class ProjectionReceiptGatewayImpl implements ProjectionReceiptGateway {
    private final JdbcClient queries;
    private final NamedParameterJdbcTemplate jdbc;
    private final TradeStorageConverter converter;
    private final Clock clock;

    public ProjectionReceiptGatewayImpl(NamedParameterJdbcTemplate jdbc, TradeStorageConverter converter, Clock clock) {
        this.jdbc = jdbc;
        this.queries = JdbcClient.create(jdbc);

        this.converter = converter;
        this.clock = clock;
    }

    @Override
    public Optional<ProjectionReceipt> find(String producer, String delivery) {
        try {
            return Optional.ofNullable(queries.sql("""
                SELECT * FROM realtime_trade_projection_receipt
                WHERE producer = :producer AND delivery_id = :delivery_id
                """)
                            .param("producer", producer)
                            .param("delivery_id", delivery)
                            .query(ProjectionReceiptDO.class)
                            .optional()
                            .orElse(null))
                    .map(converter::toReceipt);
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public void insert(ProjectionReceipt receipt) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
        var row = converter.toDO(receipt);
        var now = LocalDateTime.now(clock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = JdbcInsert.ifAbsent(
                jdbc, "uk_realtime_trade_projection_receipt_delivery", """
            INSERT INTO realtime_trade_projection_receipt (id, created_at, updated_at, delivery_id,
                business_event_id, producer, aggregate_id, source_version, projected_version, disposition,
                request_digest, caller_service_id, accepted_at)
            VALUES (:id, :createdAt, :updatedAt, :deliveryId, :businessEventId, :producer,
                :aggregateId, :sourceVersion, :projectedVersion, :disposition, :requestDigest, :callerServiceId, :acceptedAt)
            """, new BeanPropertySqlParameterSource(row));
        if (count == 0) {
            throw new ProjectionWriteRaceException("Projection delivery already exists");
        }
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }
}
