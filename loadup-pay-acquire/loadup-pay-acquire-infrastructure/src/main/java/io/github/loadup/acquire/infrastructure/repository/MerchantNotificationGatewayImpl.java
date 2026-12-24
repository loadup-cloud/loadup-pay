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
import io.github.loadup.acquire.client.enums.MerchantNotificationState;
import io.github.loadup.acquire.domain.gateway.MerchantNotificationGateway;
import io.github.loadup.acquire.domain.model.MerchantNotificationDelivery;
import io.github.loadup.acquire.domain.model.MerchantNotificationFilter;
import io.github.loadup.acquire.domain.model.MerchantNotificationSummary;
import io.github.loadup.acquire.infrastructure.converter.MerchantNotificationStorageConverter;
import io.github.loadup.acquire.infrastructure.dataobject.MerchantNotificationDeliveryDO;
import io.github.loadup.commons.domain.PageResult;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** JDBC-backed implementation of the merchant notification gateway. */
@Repository
public class MerchantNotificationGatewayImpl implements MerchantNotificationGateway {
    private static final String SUMMARY_COLUMNS = "id, event_id, order_id, payee_merchant_id, event_type, aggregate_id,"
            + " source_version, state, attempt_count, retry_max_attempts, occurred_at, expires_at, next_attempt_at,"
            + " acknowledged_at, row_version";
    private static final String COLUMNS = "id, created_at, updated_at, event_id, order_id, payee_merchant_id,"
            + " event_type, aggregate_id, source_version, body, body_digest, target_ref, signing_identity_ref,"
            + " timeout_millis, retry_initial_seconds, retry_multiplier, retry_maximum_seconds, retry_max_attempts,"
            + " retry_window_seconds, occurred_at, expires_at, next_attempt_at, attempt_count, state, route_fingerprint,"
            + " acknowledged_at, row_version";
    private final Clock clock;
    private final NamedParameterJdbcTemplate jdbc;
    private final MerchantNotificationStorageConverter converter;

    public MerchantNotificationGatewayImpl(
            MerchantNotificationStorageConverter converter, NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.clock = clock;
        this.jdbc = jdbc;
        this.converter = converter;
    }

    @Override
    public Optional<MerchantNotificationDelivery> find(String deliveryId) {
        var args = new MapSqlParameterSource().addValue("id", deliveryId);
        var row = read("id = :id", args, false);
        return row == null ? Optional.empty() : Optional.of(decode(row));
    }

    @Override
    public PageResult<MerchantNotificationSummary> page(MerchantNotificationFilter filter) {
        var args = new MapSqlParameterSource()
                .addValue("payee", filter.payeeMerchantId())
                .addValue("limit", filter.size())
                .addValue("offset", (long) (filter.page() - 1) * filter.size());
        var where = new StringBuilder("payee_merchant_id = :payee");
        if (filter.orderId() != null) {
            where.append(" AND order_id = :orderId");
            args.addValue("orderId", filter.orderId());
        }
        if (filter.eventId() != null) {
            where.append(" AND event_id = :eventId");
            args.addValue("eventId", filter.eventId());
        }
        if (filter.state() != null) {
            where.append(" AND state = :state");
            args.addValue("state", filter.state().name());
        }
        if (filter.occurredFrom() != null) {
            where.append(" AND occurred_at >= :fromTime");
            args.addValue("fromTime", filter.occurredFrom());
        }
        if (filter.occurredTo() != null) {
            where.append(" AND occurred_at < :toTime");
            args.addValue("toTime", filter.occurredTo());
        }
        long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM acquire_merchant_notification_delivery WHERE " + where, args, Long.class);
        var rows = jdbc.query(
                "SELECT "
                        + SUMMARY_COLUMNS
                        + " FROM acquire_merchant_notification_delivery WHERE "
                        + where
                        + " ORDER BY occurred_at DESC, id DESC LIMIT :limit OFFSET :offset",
                args,
                MerchantNotificationGatewayImpl::summary);
        return PageResult.of(rows, total, filter.page(), filter.size());
    }

    private static MerchantNotificationSummary summary(ResultSet row, int index) throws SQLException {
        try {
            return new MerchantNotificationSummary(
                    row.getString("id"),
                    row.getString("event_id"),
                    row.getString("order_id"),
                    row.getString("payee_merchant_id"),
                    row.getString("event_type"),
                    row.getString("aggregate_id"),
                    row.getLong("source_version"),
                    MerchantNotificationState.valueOf(row.getString("state")),
                    row.getInt("attempt_count"),
                    row.getInt("retry_max_attempts"),
                    row.getObject("occurred_at", LocalDateTime.class),
                    row.getObject("expires_at", LocalDateTime.class),
                    row.getObject("next_attempt_at", LocalDateTime.class),
                    row.getObject("acknowledged_at", LocalDateTime.class),
                    row.getLong("row_version"));
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID, corrupt);
        }
    }

    @Override
    public Optional<MerchantNotificationDelivery> findEvent(String eventId, String targetRef) {
        var args = new MapSqlParameterSource().addValue("event", eventId).addValue("target", targetRef);
        var row = read("event_id = :event AND target_ref = :target", args, false);
        return row == null ? Optional.empty() : Optional.of(decode(row));
    }

    @Override
    public Optional<MerchantNotificationDelivery> lock(String deliveryId) {
        writable();
        if (jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
        var args = new MapSqlParameterSource().addValue("id", deliveryId);
        var row = read("id = :id", args, true);
        return row == null ? Optional.empty() : Optional.of(decode(row));
    }

    @Override
    public void insert(MerchantNotificationDelivery delivery) {
        writable();
        if (delivery.rowVersion() != 0) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var row = converter.toDO(delivery);
        var now = LocalDateTime.now(clock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = JdbcInsert.ifAbsent(
                jdbc,
                "uk_acquire_merchant_notification_delivery_event_target",
                """
                    INSERT INTO acquire_merchant_notification_delivery (id, created_at, updated_at, event_id, order_id,
                        payee_merchant_id, event_type, aggregate_id, source_version, body, body_digest, target_ref, signing_identity_ref,
                        timeout_millis, retry_initial_seconds, retry_multiplier, retry_maximum_seconds, retry_max_attempts,
                        retry_window_seconds, occurred_at, expires_at, next_attempt_at, attempt_count, state, route_fingerprint, acknowledged_at, row_version)
                    VALUES (:id, :createdAt, :updatedAt, :eventId, :orderId, :payeeMerchantId, :eventType, :aggregateId,
                        :sourceVersion, :body, :bodyDigest, :targetRef, :signingIdentityRef, :timeoutMillis, :retryInitialSeconds,
                        :retryMultiplier, :retryMaximumSeconds, :retryMaxAttempts, :retryWindowSeconds, :occurredAt, :expiresAt,
                        :nextAttemptAt, :attemptCount, :state, :routeFingerprint, :acknowledgedAt, :rowVersion)
                    """,
                new BeanPropertySqlParameterSource(row));
        if (count == 0) {
            throw new AcquireWriteConflictException("Notification event target already exists");
        }
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public void update(MerchantNotificationDelivery before, MerchantNotificationDelivery after) {
        writable();
        if (!sameIdentity(before, after)
                || after.rowVersion() != increment(before.rowVersion())
                || before.routeFingerprint() != null
                        && !before.routeFingerprint().equals(after.routeFingerprint())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var patch = converter.toPatch(after);
        var args = new MapSqlParameterSource()
                .addValue("id", before.id())
                .addValue("expected", before.rowVersion())
                .addValue("expires", patch.getExpiresAt())
                .addValue("next", patch.getNextAttemptAt())
                .addValue("attempts", patch.getAttemptCount())
                .addValue("state", patch.getState())
                .addValue("fingerprint", patch.getRouteFingerprint())
                .addValue("acknowledged", patch.getAcknowledgedAt())
                .addValue("version", patch.getRowVersion())
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE acquire_merchant_notification_delivery SET expires_at = :expires, next_attempt_at = :next,
                attempt_count = :attempts, state = :state,
                route_fingerprint = COALESCE(:fingerprint, route_fingerprint), acknowledged_at = COALESCE(:acknowledged, acknowledged_at),
                row_version = :version, updated_at = :updated
            WHERE id = :id AND row_version = :expected
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    private MerchantNotificationDeliveryDO read(String predicate, MapSqlParameterSource args, boolean lock) {
        return jdbc
                .query(
                        "SELECT "
                                + COLUMNS
                                + " FROM acquire_merchant_notification_delivery WHERE "
                                + predicate
                                + (lock ? " FOR UPDATE" : ""),
                        args,
                        BeanPropertyRowMapper.newInstance(MerchantNotificationDeliveryDO.class))
                .stream()
                .findFirst()
                .orElse(null);
    }

    private MerchantNotificationDelivery decode(MerchantNotificationDeliveryDO row) {
        try {
            var value = converter.toDomain(row);
            if (row.getId() == null
                    || row.getRowVersion() == null
                    || row.getRowVersion() < 0
                    || !row.getId().equals(value.id())
                    || row.getRowVersion() != value.rowVersion()
                    || !row.getTargetRef().equals(value.policy().targetRef())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return value;
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    private boolean sameIdentity(MerchantNotificationDelivery before, MerchantNotificationDelivery after) {
        if (before == null || after == null) {
            return false;
        }
        if (before.finished()) {
            return before.state() == MerchantNotificationState.EXHAUSTED
                    && before.refundNotification()
                    && !after.nextAttemptAt().isBefore(before.nextAttemptAt())
                    && before.requeueRefund(after.nextAttemptAt()).equals(after);
        }
        return before.id().equals(after.id())
                && before.eventId().equals(after.eventId())
                && before.orderId().equals(after.orderId())
                && before.payeeMerchantId().equals(after.payeeMerchantId())
                && before.eventType().equals(after.eventType())
                && before.aggregateId().equals(after.aggregateId())
                && before.sourceVersion() == after.sourceVersion()
                && before.body().equals(after.body())
                && before.bodyDigest().equals(after.bodyDigest())
                && before.policy().equals(after.policy())
                && before.occurredAt().equals(after.occurredAt())
                && before.expiresAt().equals(after.expiresAt())
                && before.rowVersion() >= 0;
    }

    private long increment(long version) {
        try {
            return Math.incrementExact(version);
        } catch (ArithmeticException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    private void writable() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
    }
}
