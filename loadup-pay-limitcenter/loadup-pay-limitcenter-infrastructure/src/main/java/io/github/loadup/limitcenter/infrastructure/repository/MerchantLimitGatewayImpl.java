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
import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.INVALID_STATE;
import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.limitcenter.domain.gateway.LimitWriteRaceException;
import io.github.loadup.limitcenter.domain.gateway.MerchantLimitGateway;
import io.github.loadup.limitcenter.domain.model.LimitBucket;
import io.github.loadup.limitcenter.domain.model.LimitBucketKey;
import io.github.loadup.limitcenter.domain.model.LimitBucketSet;
import io.github.loadup.limitcenter.domain.model.LimitExecutionGrant;
import io.github.loadup.limitcenter.domain.model.LimitOperationGate;
import io.github.loadup.limitcenter.domain.model.LimitReservationItem;
import io.github.loadup.limitcenter.domain.model.StoredLimitReservation;
import io.github.loadup.limitcenter.infrastructure.converter.LimitStorageConverter;
import io.github.loadup.limitcenter.infrastructure.dataobject.LimitBucketDO;
import io.github.loadup.limitcenter.infrastructure.dataobject.LimitExecutionGrantDO;
import io.github.loadup.limitcenter.infrastructure.dataobject.LimitOperationGateDO;
import io.github.loadup.limitcenter.infrastructure.dataobject.LimitReservationDO;
import io.github.loadup.limitcenter.infrastructure.dataobject.LimitReservationItemDO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** JDBC-backed implementation of the merchant limit gateway. */
@Repository
public class MerchantLimitGatewayImpl implements MerchantLimitGateway {
    private static final String BUCKET_COLUMNS = "id, created_at, updated_at, rule_scope_id, merchant_id, metric, "
            + "currency, window_type, window_start, window_end, used_value, held_value, row_version";
    private static final String BUCKET_KEY = "rule_scope_id = :scope AND merchant_id = :merchant "
            + "AND metric = :metric AND currency = :currency AND window_type = :window "
            + "AND window_start = :start AND window_end = :end AND deleted = FALSE";
    private static final Comparator<LimitBucketKey> BUCKET_ORDER = Comparator.comparing(LimitBucketKey::ruleScopeId)
            .thenComparing(LimitBucketKey::merchantId)
            .thenComparing(key -> key.metric().name())
            .thenComparing(LimitBucketKey::currency)
            .thenComparing(key -> key.window().name())
            .thenComparing(key -> key.bounds().start())
            .thenComparing(key -> key.bounds().end());
    private final JdbcClient queries;
    private final LimitStorageConverter converter;
    private final NamedParameterJdbcTemplate jdbc;
    private final IdGenerator ids;
    private final Clock clock;

    public MerchantLimitGatewayImpl(
            LimitStorageConverter converter, NamedParameterJdbcTemplate jdbc, IdGenerator ids, Clock clock) {
        this.converter = converter;
        this.jdbc = jdbc;
        this.queries = JdbcClient.create(jdbc);

        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public Optional<LimitOperationGate> lockGate(String operation) {
        return lockGate(operation, false);
    }

    @Override
    public Optional<LimitOperationGate> tryLockExpiryGate(String operation) {
        var gate = lockGate(operation, true);
        if (gate.isEmpty()
                && queries.sql("""
                SELECT id FROM limit_operation_gate WHERE operation_id = :operation AND deleted = FALSE
                """)
                        .param("operation", operation)
                        .query(String.class)
                        .optional()
                        .isEmpty()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return gate;
    }

    private Optional<LimitOperationGate> lockGate(String operation, boolean skipLocked) {
        requireTransaction();
        var args = new MapSqlParameterSource("operation", operation);
        String query = """
            SELECT id, created_at, updated_at, operation_id, payment_id, state,
                   payment_source_version, no_collection_evidence_id, row_version
            FROM limit_operation_gate WHERE operation_id = :operation
                AND deleted = FALSE FOR UPDATE
            """;
        return jdbc
                .query(
                        query + (skipLocked ? " SKIP LOCKED" : ""),
                        args,
                        BeanPropertyRowMapper.newInstance(LimitOperationGateDO.class))
                .stream()
                .findFirst()
                .map(converter::toGate);
    }

    @Override
    public LimitOperationGate lockOrCreateGate(String operation, String payment) {
        requireTransaction();
        var existing = lockGate(operation);
        if (existing.isPresent()) {
            return existing.get();
        }
        // Do not endlessly retry a permanent collision with a payment bound to a different operation.
        var args = new MapSqlParameterSource("payment", payment);
        if (!jdbc.query(
                        "SELECT id FROM limit_operation_gate WHERE payment_id = :payment AND deleted = FALSE",
                        args,
                        (rs, index) -> rs.getString(1))
                .isEmpty()) {
            // Another transaction may have created this same operation since the first lookup.
            return lockGate(operation).orElseThrow(() -> new CommonException(IDEMPOTENCY_CONFLICT));
        }
        var gate = LimitOperationGate.init(operation, payment);
        var row = converter.toGateDO(gate, 0);
        var now = LocalDateTime.now(clock);
        row.setId(ids.generate());
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        try {
            JdbcInsert.ifAbsent(jdbc, "uk_limit_gate_operation", """
                INSERT INTO limit_operation_gate (id, created_at, updated_at, deleted, operation_id,
                    payment_id, state, payment_source_version, no_collection_evidence_id, row_version)
                VALUES (:id, :createdAt, :updatedAt, FALSE, :operationId, :paymentId, :state,
                    :paymentSourceVersion, :noCollectionEvidenceId, :rowVersion)
                """, new BeanPropertySqlParameterSource(row));
        } catch (DuplicateKeyException collision) {
            if (JdbcInsert.violates(collision, "uk_limit_gate_payment")) {
                throw new LimitWriteRaceException("Payment gate was concurrently created", collision);
            }
            throw collision;
        }
        return lockGate(operation).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
    }

    @Override
    public List<ExpiryCandidate> claimDueReservations(
            LocalDateTime cutoff, ExpiryCandidate after, int limit, LocalDateTime now, LocalDateTime leaseUntil) {
        requireTransaction();
        var args = new MapSqlParameterSource("cutoff", cutoff)
                .addValue("limit", limit)
                .addValue("now", now);
        String cursor = "";
        if (after != null) {
            cursor = " AND (reserve_expires_at > :after OR (reserve_expires_at = :after AND id > :id))";
            args.addValue("after", after.expiresAt()).addValue("id", after.id());
        }
        // MySQL can otherwise filesort and lock the entire backlog before applying LIMIT.
        var claimed = jdbc.query(
                """
            SELECT /*+ INDEX(limit_reservation ix_reservation_expire) */ id, operation_id, reserve_expires_at
            FROM limit_reservation
            WHERE deleted = FALSE AND state = 'RESERVED' AND reserve_expires_at <= :cutoff
              AND (expiry_lease_until IS NULL OR expiry_lease_until <= :now)
            """ + cursor + " ORDER BY reserve_expires_at, id LIMIT :limit FOR UPDATE SKIP LOCKED",
                args,
                (row, index) -> new ExpiryCandidate(
                        row.getString("id"),
                        row.getString("operation_id"),
                        row.getObject("reserve_expires_at", LocalDateTime.class)));
        if (!claimed.isEmpty()) {
            jdbc.update(
                    "UPDATE limit_reservation SET expiry_lease_until = :until WHERE id IN (:ids)",
                    new MapSqlParameterSource("until", leaseUntil)
                            .addValue(
                                    "ids",
                                    claimed.stream().map(ExpiryCandidate::id).toList()));
        }
        return claimed;
    }

    @Override
    public Optional<StoredLimitReservation> findByOperation(String operation) {
        try {
            return Optional.ofNullable(
                            queries.sql("SELECT * FROM limit_reservation WHERE deleted = FALSE AND operation_id ="
                                            + " :operation_id")
                                    .param("operation_id", operation)
                                    .query(LimitReservationDO.class)
                                    .optional()
                                    .orElse(null))
                    .map(converter::toStored);
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    private MapSqlParameterSource bucketKey(LimitBucketKey key) {
        return new MapSqlParameterSource()
                .addValue("scope", key.ruleScopeId())
                .addValue("merchant", key.merchantId())
                .addValue("metric", key.metric().name())
                .addValue("currency", key.currency())
                .addValue("window", key.window().name())
                .addValue("start", key.bounds().start())
                .addValue("end", key.bounds().end());
    }

    private Optional<LimitBucketDO> bucket(LimitBucketKey key, boolean lock) {
        return jdbc
                .query(
                        "SELECT "
                                + BUCKET_COLUMNS
                                + " FROM limit_bucket WHERE "
                                + BUCKET_KEY
                                + (lock ? " FOR UPDATE" : ""),
                        bucketKey(key),
                        BeanPropertyRowMapper.newInstance(LimitBucketDO.class))
                .stream()
                .findFirst();
    }

    @Override
    public LimitBucketSet lockBuckets(List<LimitBucketKey> keys) {
        return lockBuckets(keys, true);
    }

    @Override
    public LimitBucketSet lockExistingBuckets(List<LimitBucketKey> keys) {
        return lockBuckets(keys, false);
    }

    private LimitBucketSet lockBuckets(List<LimitBucketKey> keys, boolean createMissing) {
        requireTransaction();
        var locked = new LinkedHashMap<LimitBucketKey, LimitBucket>();
        for (var key : keys.stream().sorted(BUCKET_ORDER).toList()) {
            if (locked.containsKey(key)) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var row = bucket(key, true).orElse(null);
            if (row == null) {
                if (!createMissing) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                var initial = new LimitBucket(key, 0, 0, 0);
                var created = converter.toBucketDO(initial);
                var now = LocalDateTime.now(clock);
                created.setId(ids.generate());
                created.setCreatedAt(now);
                created.setUpdatedAt(now);
                JdbcInsert.ifAbsent(jdbc, "uk_limit_bucket", """
                    INSERT INTO limit_bucket (id, created_at, updated_at, deleted, rule_scope_id,
                        merchant_id, metric, currency, window_type, window_start, window_end, used_value, held_value, row_version)
                    VALUES (:id, :createdAt, :updatedAt, FALSE, :ruleScopeId, :merchantId, :metric,
                        :currency, :windowType, :windowStart, :windowEnd, :usedValue, :heldValue, :rowVersion)
                    """, new BeanPropertySqlParameterSource(created));
                row = bucket(key, true).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            }
            locked.put(key, converter.toBucket(row));
        }
        return new LimitBucketSet(locked);
    }

    @Override
    public void saveGate(LimitOperationGate gate) {
        requireTransaction();
        gate.requireOpen();
        var args = new MapSqlParameterSource("operation", gate.operationId())
                .addValue("payment", gate.paymentId())
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE limit_operation_gate SET state = 'OPEN', row_version = 1, updated_at = :updated
            WHERE operation_id = :operation AND payment_id = :payment
                AND state = 'INIT' AND row_version = 0 AND deleted = FALSE
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public void insertReservation(
            StoredLimitReservation stored,
            List<LimitReservationItem> details,
            LimitBucketSet before,
            LimitBucketSet after) {
        requireTransaction();
        if (!before.buckets().keySet().equals(after.buckets().keySet())
                || details.size() != before.buckets().size()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        updateBuckets(before, after);
        var reservation = converter.toReservationDO(stored);
        var now = LocalDateTime.now(clock);
        reservation.setCreatedAt(now);
        reservation.setUpdatedAt(now);
        int inserted = jdbc.update("""
            INSERT INTO limit_reservation (id, created_at, updated_at, deleted, operation_id, payment_id,
                order_id, payee_merchant_id, amount_minor, currency, policy_id, policy_version, policy_hash,
                request_digest, caller_service_id, initiated_at, state, reserve_expires_at, active_attempt_id,
                execution_epoch, payment_source_version, row_version)
            VALUES (:id, :createdAt, :updatedAt, FALSE, :operationId, :paymentId, :orderId,
                :payeeMerchantId, :amountMinor, :currency, :policyId, :policyVersion, :policyHash, :requestDigest,
                :callerServiceId, :initiatedAt, :state, :reserveExpiresAt, :activeAttemptId, :executionEpoch,
                :paymentSourceVersion, :rowVersion)
            """, new BeanPropertySqlParameterSource(reservation));
        if (inserted != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
        var seen = new HashSet<LimitBucketKey>();
        for (var item : details) {
            if (!item.reservationId().equals(stored.reservation().id())
                    || !seen.add(item.bucket())
                    || !before.buckets().containsKey(item.bucket())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var row = bucket(item.bucket(), false).orElse(null);
            if (row == null) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var detail = converter.toItemDO(item, row.getId());
            detail.setCreatedAt(now);
            detail.setUpdatedAt(now);
            int count = jdbc.update("""
                INSERT INTO limit_reservation_item (id, created_at, updated_at, deleted, reservation_id,
                    bucket_id, reserved_value, consumed_value, restored_value)
                VALUES (:id, :createdAt, :updatedAt, FALSE, :reservationId, :bucketId,
                    :reservedValue, :consumedValue, :restoredValue)
                """, new BeanPropertySqlParameterSource(detail));
            if (count != 1) {
                throw new CommonException(CONCURRENT_UPDATE);
            }
        }
    }

    @Override
    public void updateBuckets(LimitBucketSet before, LimitBucketSet after) {
        requireTransaction();
        if (!before.buckets().keySet().equals(after.buckets().keySet())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        for (var key : before.buckets().keySet().stream().sorted(BUCKET_ORDER).toList()) {
            if (before.buckets().get(key).equals(after.buckets().get(key))) {
                continue;
            }
            var next = after.buckets().get(key);
            var args = bucketKey(key)
                    .addValue("used", next.used())
                    .addValue("held", next.held())
                    .addValue("version", next.version())
                    .addValue("expected", before.buckets().get(key).version())
                    .addValue("updated", LocalDateTime.now(clock));
            int changed = jdbc.update(
                    "UPDATE limit_bucket SET used_value = :used, held_value = :held, "
                            + "row_version = :version, updated_at = :updated WHERE "
                            + BUCKET_KEY
                            + " AND row_version = :expected",
                    args);
            if (changed != 1) {
                throw new CommonException(CONCURRENT_UPDATE);
            }
        }
    }

    @Override
    public void updateReservation(StoredLimitReservation stored, long expectedVersion) {
        requireTransaction();
        var value = stored.reservation();
        var args = new MapSqlParameterSource("id", value.id())
                .addValue("operation", value.operationId())
                .addValue("payment", value.paymentId())
                .addValue("state", value.state().name())
                .addValue("attempt", value.activeAttemptId())
                .addValue("epoch", value.executionEpoch())
                .addValue("source", value.paymentSourceVersion())
                .addValue("version", value.version())
                .addValue("expected", expectedVersion)
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE limit_reservation SET state = :state, active_attempt_id = :attempt, execution_epoch = :epoch,
                payment_source_version = :source, row_version = :version, updated_at = :updated
            WHERE id = :id AND operation_id = :operation AND payment_id = :payment
                AND row_version = :expected AND deleted = FALSE
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public List<LimitReservationItem> loadItems(String reservationId) {
        // Item mutation shares the operation gate. These reads never acquire bucket locks out of order.
        return queries
                .sql("SELECT * FROM limit_reservation_item WHERE deleted = FALSE AND reservation_id = :reservation_id")
                .param("reservation_id", reservationId)
                .query(LimitReservationItemDO.class)
                .list()
                .stream()
                .map(row -> {
                    var bucket = Optional.ofNullable(
                                    queries.sql("SELECT * FROM limit_bucket WHERE deleted = FALSE AND id = :id")
                                            .param("id", row.getBucketId())
                                            .query(LimitBucketDO.class)
                                            .optional()
                                            .orElse(null))
                            .orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
                    return converter.toItem(row, converter.toKey(bucket));
                })
                .toList();
    }

    @Override
    public Optional<LimitExecutionGrant> findExecutionGrant(String operation, long epoch) {
        try {
            return Optional.ofNullable(queries.sql("""
                SELECT * FROM limit_execution_grant
                WHERE deleted = FALSE AND operation_id = :operation_id AND execution_epoch = :execution_epoch
                """)
                            .param("operation_id", operation)
                            .param("execution_epoch", epoch)
                            .query(LimitExecutionGrantDO.class)
                            .optional()
                            .orElse(null))
                    .map(converter::toExecutionGrant);
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public void insertExecutionGrant(LimitExecutionGrant grant) {
        requireTransaction();
        var row = converter.toExecutionGrantDO(grant);
        var now = LocalDateTime.now(clock);
        row.setId(ids.generate());
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int inserted = jdbc.update("""
            INSERT INTO limit_execution_grant (id, created_at, updated_at, deleted, operation_id,
                payment_id, attempt_id, execution_epoch, request_key, permit_key_id, permit_hash)
            VALUES (:id, :createdAt, :updatedAt, FALSE, :operationId, :paymentId, :attemptId,
                :executionEpoch, :requestKey, :permitKeyId, :permitHash)
            """, new BeanPropertySqlParameterSource(row));
        if (inserted != 1) {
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
