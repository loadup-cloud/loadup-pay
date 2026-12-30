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
import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.INVALID_STATE;
import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.SNAPSHOT_INVALID;
import static io.github.loadup.realtime.client.error.RealtimeResultCodeEnum.SOURCE_CONFLICT;

import io.github.loadup.commons.domain.PageResult;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.TransactionGuard;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.realtime.app.port.TradeProjectionCodec;
import io.github.loadup.realtime.domain.gateway.ProjectionWriteRaceException;
import io.github.loadup.realtime.domain.gateway.TradeProjectionGateway;
import io.github.loadup.realtime.domain.gateway.TradeQueryGateway;
import io.github.loadup.realtime.domain.model.ProjectionAdvance;
import io.github.loadup.realtime.domain.model.ProjectionFacts;
import io.github.loadup.realtime.domain.model.TradeLocation;
import io.github.loadup.realtime.domain.model.TradeOrderProjection;
import io.github.loadup.realtime.domain.model.TradePageFilter;
import io.github.loadup.realtime.domain.model.TradePaymentProjection;
import io.github.loadup.realtime.domain.model.TradeRefundProjection;
import io.github.loadup.realtime.domain.model.TradeRefundRequestProjection;
import io.github.loadup.realtime.domain.model.TradeRefundSummary;
import io.github.loadup.realtime.infrastructure.converter.TradeStorageConverter;
import io.github.loadup.realtime.infrastructure.dataobject.TradeOrderDO;
import io.github.loadup.realtime.infrastructure.dataobject.TradePaymentDO;
import io.github.loadup.realtime.infrastructure.dataobject.TradeRefundDO;
import io.github.loadup.realtime.infrastructure.dataobject.TradeRefundRequestDO;
import io.github.loadup.realtime.infrastructure.dataobject.TradeSummaryDO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** JDBC-backed implementation of the trade projection and query gateways. */
@Repository
public class TradeProjectionGatewayImpl implements TradeProjectionGateway, TradeQueryGateway {
    private static final String ORDER_COLUMNS = "id, created_at, updated_at, order_id, payee_merchant_id, "
            + "merchant_order_no, state, business_created_at, source_version, content_hash, payload, snapshot_at";
    private static final String PAYMENT_COLUMNS =
            "id, created_at, updated_at, payment_id, order_id, payee_merchant_id, "
                    + "state, business_created_at, source_version, content_hash, payload, snapshot_at";
    private static final String REFUND_COLUMNS =
            "id, created_at, updated_at, refund_id, refund_request_id, payment_id, order_id, payee_merchant_id, state,"
                    + " business_created_at, source_version, content_hash, payload, snapshot_at";
    private final JdbcClient queries;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final TradeStorageConverter converter;
    private final TradeProjectionCodec codec;
    private final IdGenerator ids;

    public TradeProjectionGatewayImpl(
            TradeStorageConverter converter,
            TradeProjectionCodec codec,
            IdGenerator ids,
            NamedParameterJdbcTemplate jdbc,
            Clock clock) {
        this.jdbc = jdbc;
        this.queries = JdbcClient.create(jdbc);

        this.clock = clock;
        this.converter = converter;
        this.codec = codec;
        this.ids = ids;
    }

    private Optional<TradeOrderDO> order(String orderId, String payee, boolean lock) {
        if (!lock) {
            var row = payee == null
                    ? queries.sql("SELECT * FROM realtime_trade_order_projection WHERE order_id = :order_id")
                            .param("order_id", orderId)
                            .query(TradeOrderDO.class)
                            .optional()
                            .orElse(null)
                    : queries.sql("""
                        SELECT * FROM realtime_trade_order_projection
                        WHERE order_id = :order_id AND payee_merchant_id = :payee_merchant_id
                        """)
                            .param("order_id", orderId)
                            .param("payee_merchant_id", payee)
                            .query(TradeOrderDO.class)
                            .optional()
                            .orElse(null);
            return Optional.ofNullable(row);
        }
        var args = new MapSqlParameterSource().addValue("orderId", orderId).addValue("payee", payee);
        return jdbc
                .query(
                        "SELECT "
                                + ORDER_COLUMNS
                                + " FROM realtime_trade_order_projection WHERE "
                                + "order_id = :orderId"
                                + (payee == null ? "" : " AND payee_merchant_id = :payee")
                                + " FOR UPDATE",
                        args,
                        BeanPropertyRowMapper.newInstance(TradeOrderDO.class))
                .stream()
                .findFirst();
    }

    private TradeOrderProjection read(TradeOrderDO row) {
        TradeOrderProjection value;
        try {
            value = codec.order(row.getPayload(), row.getContentHash(), row.getSnapshotAt());
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID, corrupt);
        }
        if (row.getSourceVersion() != value.source().number()
                || !row.getOrderId().equals(value.orderId())
                || !row.getPayeeMerchantId().equals(value.payeeMerchantId())
                || !row.getMerchantOrderNo().equals(value.merchantOrderNo())
                || !row.getState().equals(value.state())
                || !row.getBusinessCreatedAt().equals(value.orderCreatedAt())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return value;
    }

    // Serialize first inserts for one order, including child projections delivered before the order.
    private void lockLocation(String orderId) {
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(:id, 731))", Map.of("id", orderId), Object.class);
    }

    private void inheritLocation(String table, String orderId) {
        jdbc.update("UPDATE " + table + """
                 AS c SET store_id=o.store_id, store_code=o.store_code, store_name=o.store_name,
                     merchant_code=o.merchant_code, merchant_name=o.merchant_name, routing_profile_ref=o.routing_profile_ref
                FROM realtime_trade_order_projection o
                WHERE o.order_id=:id AND c.order_id=o.order_id AND c.payee_merchant_id=o.payee_merchant_id
                  AND c.routing_profile_ref IS NULL AND o.routing_profile_ref IS NOT NULL
                """, Map.of("id", orderId));
    }

    @Override
    public ProjectionAdvance applyOrderIfNewer(TradeOrderProjection value, String factsHash) {
        TransactionGuard.requireWritable(jdbc, INVALID_STATE);
        String payload = codec.encode(value);
        if (!codec.hash(payload).equals(factsHash)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var row = order(value.orderId(), null, true).orElse(null);
        if (row == null) {
            lockLocation(value.orderId());
            var created = converter.toDO(ids.generate(), value, factsHash, payload);
            var now = LocalDateTime.now(clock);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            int count = JdbcInsert.ifAbsent(
                    jdbc,
                    "uk_realtime_trade_order_projection_order_id",
                    """
                INSERT INTO realtime_trade_order_projection (id, created_at, updated_at, order_id,
                    payee_merchant_id, merchant_order_no, state, business_created_at, source_version,
                    content_hash, payload, snapshot_at,
                    store_id, store_code, store_name, merchant_code, merchant_name, routing_profile_ref)
                VALUES (:id, :createdAt, :updatedAt, :orderId, :payeeMerchantId,
                    :merchantOrderNo, :state, :businessCreatedAt, :sourceVersion, :contentHash, :payload, :snapshotAt,
                    CAST(:payload AS jsonb)->>'storeId',
                    CAST(:payload AS jsonb)->>'storeCode',
                    CAST(:payload AS jsonb)->>'storeName',
                    CAST(:payload AS jsonb)->>'merchantCode',
                    CAST(:payload AS jsonb)->>'merchantName',
                    CAST(:payload AS jsonb)->>'routingProfileRef')
                """,
                    new BeanPropertySqlParameterSource(created));
            if (count == 0) {
                throw new ProjectionWriteRaceException("Order projection business key already exists");
            }
            if (count != 1) {
                throw new CommonException(CONCURRENT_UPDATE);
            }
            inheritLocation("realtime_trade_payment_projection", value.orderId());
            inheritLocation("realtime_trade_refund_projection", value.orderId());
            inheritLocation("realtime_trade_refund_request_projection", value.orderId());
            inheritLocation("realtime_trade_refund_summary", value.orderId());
            return new ProjectionAdvance("APPLIED", value.source().number());
        }
        var previous = read(row);
        if (!ProjectionFacts.compatible(previous, value)) {
            throw new CommonException(SOURCE_CONFLICT);
        }
        if (row.getSourceVersion() > value.source().number()) {
            return new ProjectionAdvance("STALE", row.getSourceVersion());
        }
        if (row.getSourceVersion() == value.source().number()) {
            if (!row.getContentHash().equals(factsHash)) {
                throw new CommonException(SOURCE_CONFLICT);
            }
            return new ProjectionAdvance("DUPLICATE", row.getSourceVersion());
        }
        var args = new MapSqlParameterSource()
                .addValue("orderId", value.orderId())
                .addValue("version", value.source().number())
                .addValue("expected", row.getSourceVersion())
                .addValue("state", value.state())
                .addValue("hash", factsHash)
                .addValue("payload", payload)
                .addValue("snapshot", value.snapshotAt())
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE realtime_trade_order_projection SET state = :state, source_version = :version, content_hash = :hash,
                payload = :payload, snapshot_at = :snapshot, updated_at = :updated
            WHERE order_id = :orderId AND source_version = :expected
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
        return new ProjectionAdvance("APPLIED", value.source().number());
    }

    private Optional<TradePaymentDO> payment(String paymentId, boolean lock) {
        if (!lock) {
            return Optional.ofNullable(
                    queries.sql("SELECT * FROM realtime_trade_payment_projection WHERE payment_id = :payment_id")
                            .param("payment_id", paymentId)
                            .query(TradePaymentDO.class)
                            .optional()
                            .orElse(null));
        }
        var args = new MapSqlParameterSource().addValue("paymentId", paymentId);
        return jdbc
                .query(
                        "SELECT "
                                + PAYMENT_COLUMNS
                                + " FROM realtime_trade_payment_projection WHERE "
                                + "payment_id = :paymentId FOR UPDATE",
                        args,
                        BeanPropertyRowMapper.newInstance(TradePaymentDO.class))
                .stream()
                .findFirst();
    }

    private TradePaymentProjection read(TradePaymentDO row) {
        TradePaymentProjection value;
        try {
            value = codec.payment(row.getPayload(), row.getContentHash(), row.getSnapshotAt());
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID, corrupt);
        }
        if (row.getSourceVersion() != value.source().number()
                || !row.getPaymentId().equals(value.paymentId())
                || !row.getOrderId().equals(value.orderId())
                || !row.getPayeeMerchantId().equals(value.payeeMerchantId())
                || !row.getState().equals(value.state())
                || !row.getBusinessCreatedAt().equals(value.initiatedAt())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return value;
    }

    @Override
    public ProjectionAdvance applyPaymentIfNewer(TradePaymentProjection value, String factsHash) {
        TransactionGuard.requireWritable(jdbc, INVALID_STATE);
        String payload = codec.encode(value);
        if (!codec.hash(payload).equals(factsHash)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var row = payment(value.paymentId(), true).orElse(null);
        if (row == null) {
            lockLocation(value.orderId());
            var created = converter.toDO(ids.generate(), value, factsHash, payload);
            var now = LocalDateTime.now(clock);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            int count = JdbcInsert.ifAbsent(
                    jdbc,
                    "uk_realtime_trade_payment_projection_payment_id",
                    """
                INSERT INTO realtime_trade_payment_projection (id, created_at, updated_at, payment_id,
                    order_id, payee_merchant_id, state, business_created_at, source_version, content_hash, payload, snapshot_at, binding_revision_id)
                VALUES (:id, :createdAt, :updatedAt, :paymentId, :orderId, :payeeMerchantId,
                    :state, :businessCreatedAt, :sourceVersion, :contentHash, :payload, :snapshotAt, CAST(:payload AS jsonb)->>'bindingRevisionId')
                """,
                    new BeanPropertySqlParameterSource(created));
            if (count == 0) {
                throw new ProjectionWriteRaceException("Payment projection business key already exists");
            }
            if (count != 1) {
                throw new CommonException(CONCURRENT_UPDATE);
            }
            inheritLocation("realtime_trade_payment_projection", value.orderId());
            return new ProjectionAdvance("APPLIED", value.source().number());
        }
        var previous = read(row);
        if (!ProjectionFacts.compatible(previous, value)) {
            throw new CommonException(SOURCE_CONFLICT);
        }
        if (row.getSourceVersion() > value.source().number()) {
            return new ProjectionAdvance("STALE", row.getSourceVersion());
        }
        if (row.getSourceVersion() == value.source().number()) {
            if (!row.getContentHash().equals(factsHash)) {
                throw new CommonException(SOURCE_CONFLICT);
            }
            return new ProjectionAdvance("DUPLICATE", row.getSourceVersion());
        }
        var args = new MapSqlParameterSource()
                .addValue("paymentId", value.paymentId())
                .addValue("version", value.source().number())
                .addValue("expected", row.getSourceVersion())
                .addValue("state", value.state())
                .addValue("hash", factsHash)
                .addValue("payload", payload)
                .addValue("snapshot", value.snapshotAt())
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE realtime_trade_payment_projection SET
                binding_revision_id = COALESCE(CAST(:payload AS jsonb)->>'bindingRevisionId', binding_revision_id), state = :state, source_version = :version, content_hash = :hash,
                payload = :payload, snapshot_at = :snapshot, updated_at = :updated
            WHERE payment_id = :paymentId AND source_version = :expected
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
        return new ProjectionAdvance("APPLIED", value.source().number());
    }

    private Optional<TradeRefundDO> refund(String refundId, boolean lock) {
        if (!lock) {
            return Optional.ofNullable(
                    queries.sql("SELECT * FROM realtime_trade_refund_projection WHERE refund_id = :refund_id")
                            .param("refund_id", refundId)
                            .query(TradeRefundDO.class)
                            .optional()
                            .orElse(null));
        }
        var args = new MapSqlParameterSource().addValue("refundId", refundId);
        return jdbc
                .query(
                        "SELECT "
                                + REFUND_COLUMNS
                                + " FROM realtime_trade_refund_projection WHERE "
                                + "refund_id = :refundId FOR UPDATE",
                        args,
                        BeanPropertyRowMapper.newInstance(TradeRefundDO.class))
                .stream()
                .findFirst();
    }

    private TradeRefundProjection read(TradeRefundDO row) {
        TradeRefundProjection value;
        try {
            value = codec.refund(row.getPayload(), row.getContentHash(), row.getSnapshotAt());
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID, corrupt);
        }
        if (row.getSourceVersion() != value.source().number()
                || !row.getRefundId().equals(value.refundId())
                || !row.getRefundRequestId().equals(value.refundRequestId())
                || !row.getPaymentId().equals(value.paymentId())
                || !row.getOrderId().equals(value.orderId())
                || !row.getPayeeMerchantId().equals(value.payeeMerchantId())
                || !row.getState().equals(value.state())
                || !row.getBusinessCreatedAt().equals(value.refundCreatedAt())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return value;
    }

    @Override
    public ProjectionAdvance applyRefundIfNewer(TradeRefundProjection value, String factsHash) {
        TransactionGuard.requireWritable(jdbc, INVALID_STATE);
        String payload = codec.encode(value);
        if (!codec.hash(payload).equals(factsHash)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var row = refund(value.refundId(), true).orElse(null);
        if (row == null) {
            lockLocation(value.orderId());
            var created = converter.toDO(ids.generate(), value, factsHash, payload);
            var now = LocalDateTime.now(clock);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            int count = JdbcInsert.ifAbsent(
                    jdbc,
                    "uk_realtime_trade_refund_projection_refund_id",
                    """
                INSERT INTO realtime_trade_refund_projection (id, created_at, updated_at, refund_id,
                    refund_request_id, payment_id, order_id, payee_merchant_id, state, business_created_at,
                    source_version, content_hash, payload, snapshot_at)
                VALUES (:id, :createdAt, :updatedAt, :refundId, :refundRequestId, :paymentId,
                    :orderId, :payeeMerchantId, :state, :businessCreatedAt, :sourceVersion, :contentHash, :payload, :snapshotAt)
                """,
                    new BeanPropertySqlParameterSource(created));
            if (count == 0) {
                throw new ProjectionWriteRaceException("Refund projection business key already exists");
            }
            if (count != 1) {
                throw new CommonException(CONCURRENT_UPDATE);
            }
            inheritLocation("realtime_trade_refund_projection", value.orderId());
            return new ProjectionAdvance("APPLIED", value.source().number());
        }
        var previous = read(row);
        if (!ProjectionFacts.compatible(previous, value)) {
            throw new CommonException(SOURCE_CONFLICT);
        }
        if (row.getSourceVersion() > value.source().number()) {
            return new ProjectionAdvance("STALE", row.getSourceVersion());
        }
        if (row.getSourceVersion() == value.source().number()) {
            if (!row.getContentHash().equals(factsHash)) {
                throw new CommonException(SOURCE_CONFLICT);
            }
            return new ProjectionAdvance("DUPLICATE", row.getSourceVersion());
        }
        var args = new MapSqlParameterSource()
                .addValue("refundId", value.refundId())
                .addValue("version", value.source().number())
                .addValue("expected", row.getSourceVersion())
                .addValue("state", value.state())
                .addValue("hash", factsHash)
                .addValue("payload", payload)
                .addValue("snapshot", value.snapshotAt())
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE realtime_trade_refund_projection SET state = :state, source_version = :version, content_hash = :hash,
                payload = :payload, snapshot_at = :snapshot, updated_at = :updated
            WHERE refund_id = :refundId AND source_version = :expected
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
        return new ProjectionAdvance("APPLIED", value.source().number());
    }

    private Optional<TradeSummaryDO> summary(String order, String payee, boolean lock) {
        if (!lock) {
            return Optional.ofNullable(
                    payee == null
                            ? queries.sql("SELECT * FROM realtime_trade_refund_summary WHERE order_id = :order_id")
                                    .param("order_id", order)
                                    .query(TradeSummaryDO.class)
                                    .optional()
                                    .orElse(null)
                            : queries.sql("""
                                SELECT * FROM realtime_trade_refund_summary
                                WHERE order_id = :order_id AND payee_merchant_id = :payee_merchant_id
                                """)
                                    .param("order_id", order)
                                    .param("payee_merchant_id", payee)
                                    .query(TradeSummaryDO.class)
                                    .optional()
                                    .orElse(null));
        }
        var args = new MapSqlParameterSource().addValue("orderId", order).addValue("payee", payee);
        return jdbc
                .query(
                        "SELECT id, created_at, updated_at, order_id, payee_merchant_id, source_version, "
                                + "content_hash, payload, snapshot_at FROM realtime_trade_refund_summary WHERE "
                                + "order_id = :orderId"
                                + (payee == null ? "" : " AND payee_merchant_id = :payee")
                                + " FOR UPDATE",
                        args,
                        BeanPropertyRowMapper.newInstance(TradeSummaryDO.class))
                .stream()
                .findFirst();
    }

    private TradeRefundSummary read(TradeSummaryDO row) {
        TradeRefundSummary value;
        try {
            value = codec.summary(row.getPayload(), row.getContentHash(), row.getSnapshotAt());
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID, corrupt);
        }
        if (row.getSourceVersion() != value.source().number()
                || !row.getOrderId().equals(value.orderId())
                || !row.getPayeeMerchantId().equals(value.payeeMerchantId())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return value;
    }

    private Optional<TradeRefundRequestDO> refundRequest(String payee, String requestId, String merchantRefundNo) {
        var sql = new StringBuilder("SELECT * FROM realtime_trade_refund_request_projection WHERE ");
        var args = new MapSqlParameterSource();
        if (payee != null) {
            sql.append("payee_merchant_id = :payee AND ");
            args.addValue("payee", payee);
        }
        if (requestId != null) {
            sql.append("refund_request_id = :requestId");
            args.addValue("requestId", requestId);
        } else {
            sql.append("merchant_refund_no = :merchantRefundNo");
            args.addValue("merchantRefundNo", merchantRefundNo);
        }
        return queries.sql(sql.toString())
                .params(args.getValues())
                .query(TradeRefundRequestDO.class)
                .optional();
    }

    private Optional<TradeRefundRequestDO> refundRequestForUpdate(String requestId) {
        var args = new MapSqlParameterSource().addValue("requestId", requestId);
        return jdbc
                .query(
                        "SELECT * FROM realtime_trade_refund_request_projection WHERE "
                                + "refund_request_id = :requestId FOR UPDATE",
                        args,
                        BeanPropertyRowMapper.newInstance(TradeRefundRequestDO.class))
                .stream()
                .findFirst();
    }

    private TradeRefundRequestProjection read(TradeRefundRequestDO row) {
        TradeRefundRequestProjection value;
        try {
            value = codec.refundRequest(row.getPayload(), row.getContentHash(), row.getSnapshotAt());
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID, corrupt);
        }
        if (row.getSourceVersion() != value.source().number()
                || !row.getRefundRequestId().equals(value.refundRequestId())
                || !row.getOrderId().equals(value.orderId())
                || !row.getPayeeMerchantId().equals(value.payeeMerchantId())
                || !row.getMerchantRefundNo().equals(value.merchantRefundNo())
                || !row.getState().equals(value.state())
                || !row.getBusinessCreatedAt().equals(value.refundCreatedAt())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return value;
    }

    @Override
    public ProjectionAdvance applyRefundRequestIfNewer(TradeRefundRequestProjection value, String factsHash) {
        TransactionGuard.requireWritable(jdbc, INVALID_STATE);
        String payload = codec.encode(value);
        if (!codec.hash(payload).equals(factsHash)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var row = refundRequestForUpdate(value.refundRequestId()).orElse(null);
        if (row == null) {
            lockLocation(value.orderId());
            var created = converter.toDO(ids.generate(), value, factsHash, payload);
            var now = LocalDateTime.now(clock);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            int count = insertRefundRequestIfAbsent(created);
            if (count == 0) {
                throw new ProjectionWriteRaceException("Refund request projection business key already exists");
            }
            if (count != 1) {
                throw new CommonException(CONCURRENT_UPDATE);
            }
            inheritLocation("realtime_trade_refund_request_projection", value.orderId());
            return new ProjectionAdvance("APPLIED", value.source().number());
        }
        var previous = read(row);
        if (!ProjectionFacts.compatible(previous, value)) {
            throw new CommonException(SOURCE_CONFLICT);
        }
        if (row.getSourceVersion() > value.source().number()) {
            return new ProjectionAdvance("STALE", row.getSourceVersion());
        }
        if (row.getSourceVersion() == value.source().number()) {
            if (!row.getContentHash().equals(factsHash)) {
                throw new CommonException(SOURCE_CONFLICT);
            }
            return new ProjectionAdvance("DUPLICATE", row.getSourceVersion());
        }
        var args = new MapSqlParameterSource()
                .addValue("requestId", value.refundRequestId())
                .addValue("version", value.source().number())
                .addValue("expected", row.getSourceVersion())
                .addValue("state", value.state())
                .addValue("hash", factsHash)
                .addValue("payload", payload)
                .addValue("snapshot", value.snapshotAt())
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE realtime_trade_refund_request_projection SET state = :state, source_version = :version,
                content_hash = :hash, payload = :payload, snapshot_at = :snapshot, updated_at = :updated
            WHERE refund_request_id = :requestId AND source_version = :expected
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
        return new ProjectionAdvance("APPLIED", value.source().number());
    }

    private int insertRefundRequestIfAbsent(TradeRefundRequestDO created) {
        try {
            return JdbcInsert.ifAbsent(
                    jdbc,
                    "uk_realtime_trade_refund_request_projection_refund_request_id",
                    """
                INSERT INTO realtime_trade_refund_request_projection (id, created_at, updated_at,
                    refund_request_id, order_id, payee_merchant_id, merchant_refund_no, state,
                    business_created_at, source_version, content_hash, payload, snapshot_at)
                VALUES (:id, :createdAt, :updatedAt, :refundRequestId, :orderId, :payeeMerchantId,
                    :merchantRefundNo, :state, :businessCreatedAt, :sourceVersion, :contentHash, :payload, :snapshotAt)
                """,
                    new BeanPropertySqlParameterSource(created));
        } catch (DuplicateKeyException collision) {
            if (!JdbcInsert.violates(collision, "uk_realtime_trade_refund_request_projection_merchant_refund_no")) {
                throw collision;
            }
            var occupant = refundRequest(created.getPayeeMerchantId(), null, created.getMerchantRefundNo())
                    .orElse(null);
            if (occupant != null && !Objects.equals(occupant.getRefundRequestId(), created.getRefundRequestId())) {
                throw new CommonException(SOURCE_CONFLICT);
            }
            return 0;
        }
    }

    @Override
    public Optional<TradeRefundRequestProjection> findRefundRequest(
            String payee, String refundRequestId, String merchantRefundNo) {
        return refundRequest(payee, refundRequestId, merchantRefundNo).map(this::read);
    }

    @Override
    public ProjectionAdvance applyRefundSummaryIfNewer(TradeRefundSummary value, String factsHash) {
        TransactionGuard.requireWritable(jdbc, INVALID_STATE);
        String payload = codec.encode(value);
        if (!codec.hash(payload).equals(factsHash)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var row = summary(value.orderId(), null, true).orElse(null);
        if (row == null) {
            lockLocation(value.orderId());
            var created = converter.toDO(ids.generate(), value, factsHash, payload);
            var now = LocalDateTime.now(clock);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            int count = JdbcInsert.ifAbsent(
                    jdbc,
                    "uk_realtime_trade_refund_summary_order_id",
                    """
                INSERT INTO realtime_trade_refund_summary (id, created_at, updated_at, order_id,
                    payee_merchant_id, source_version, content_hash, payload, snapshot_at)
                VALUES (:id, :createdAt, :updatedAt, :orderId, :payeeMerchantId,
                    :sourceVersion, :contentHash, :payload, :snapshotAt)
                """,
                    new BeanPropertySqlParameterSource(created));
            if (count == 0) {
                throw new ProjectionWriteRaceException("Refund summary business key already exists");
            }
            if (count != 1) {
                throw new CommonException(CONCURRENT_UPDATE);
            }
            inheritLocation("realtime_trade_refund_summary", value.orderId());
            return new ProjectionAdvance("APPLIED", value.source().number());
        }
        var previous = read(row);
        if (!ProjectionFacts.compatible(previous, value)) {
            throw new CommonException(SOURCE_CONFLICT);
        }
        if (row.getSourceVersion() > value.source().number()) {
            return new ProjectionAdvance("STALE", row.getSourceVersion());
        }
        if (row.getSourceVersion() == value.source().number()) {
            if (!row.getContentHash().equals(factsHash)) {
                throw new CommonException(SOURCE_CONFLICT);
            }
            return new ProjectionAdvance("DUPLICATE", row.getSourceVersion());
        }
        var args = new MapSqlParameterSource()
                .addValue("orderId", value.orderId())
                .addValue("version", value.source().number())
                .addValue("expected", row.getSourceVersion())
                .addValue("hash", factsHash)
                .addValue("payload", payload)
                .addValue("snapshot", value.snapshotAt())
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE realtime_trade_refund_summary SET source_version = :version, content_hash = :hash, payload = :payload,
                snapshot_at = :snapshot, updated_at = :updated
            WHERE order_id = :orderId AND source_version = :expected
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
        return new ProjectionAdvance("APPLIED", value.source().number());
    }

    @Override
    public Optional<TradeOrderProjection> findOrder(String payee, String orderId) {
        return order(orderId, payee, false).map(this::read);
    }

    @Override
    public Optional<TradeRefundSummary> findRefundSummary(String payee, String orderId) {
        return summary(orderId, payee, false).map(this::read);
    }

    @Override
    public Map<String, TradeRefundSummary> refundSummaries(String payee, Set<String> orderIds) {
        if (orderIds.isEmpty()) {
            return Map.of();
        }
        if (orderIds.size() > 100) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var args = new MapSqlParameterSource().addValue("orders", orderIds);
        var sql = new StringBuilder("""
            SELECT id, created_at, updated_at, order_id, payee_merchant_id, source_version,
                   content_hash, payload, snapshot_at FROM realtime_trade_refund_summary
            WHERE order_id IN (:orders)
            """);
        if (payee != null) {
            sql.append(" AND payee_merchant_id = :payee");
            args.addValue("payee", payee);
        }
        var values = jdbc.query(sql.toString(), args, BeanPropertyRowMapper.newInstance(TradeSummaryDO.class));
        var result = new HashMap<String, TradeRefundSummary>();
        for (var row : values) {
            var value = read(row);
            result.put(value.orderId(), value);
        }
        return Map.copyOf(result);
    }

    @Override
    public PageResult<TradeOrderProjection> orders(TradePageFilter filter) {
        var args = pageArgs(filter);
        var where = commonFilter(filter, args);
        if (filter.merchantOrderNo() != null) {
            where.append(" AND merchant_order_no = :merchantOrder");
            args.addValue("merchantOrder", filter.merchantOrderNo());
        }
        String from = " FROM realtime_trade_order_projection" + where;
        var rows = jdbc.query(
                "SELECT "
                        + ORDER_COLUMNS
                        + from
                        + " ORDER BY business_created_at DESC, order_id DESC LIMIT :size OFFSET :offset",
                args,
                BeanPropertyRowMapper.newInstance(TradeOrderDO.class));
        return new PageResult<>(
                rows.stream().map(this::read).toList(), count(from, args), filter.page(), filter.size());
    }

    @Override
    public PageResult<TradePaymentProjection> payments(TradePageFilter filter) {
        var args = pageArgs(filter);
        var where = commonFilter(filter, args);
        if (filter.orderId() != null) {
            where.append(" AND order_id = :orderId");
            args.addValue("orderId", filter.orderId());
        }
        String from = " FROM realtime_trade_payment_projection" + where;
        var rows = jdbc.query(
                "SELECT "
                        + PAYMENT_COLUMNS
                        + from
                        + " ORDER BY business_created_at DESC, payment_id DESC LIMIT :size OFFSET :offset",
                args,
                BeanPropertyRowMapper.newInstance(TradePaymentDO.class));
        return new PageResult<>(
                rows.stream().map(this::read).toList(), count(from, args), filter.page(), filter.size());
    }

    @Override
    public PageResult<TradeRefundProjection> refunds(TradePageFilter filter) {
        var args = pageArgs(filter);
        var where = commonFilter(filter, args);
        if (filter.orderId() != null) {
            where.append(" AND order_id = :orderId");
            args.addValue("orderId", filter.orderId());
        }
        if (filter.refundRequestId() != null) {
            where.append(" AND refund_request_id = :requestId");
            args.addValue("requestId", filter.refundRequestId());
        }
        String from = " FROM realtime_trade_refund_projection" + where;
        var rows = jdbc.query(
                "SELECT "
                        + REFUND_COLUMNS
                        + from
                        + " ORDER BY business_created_at DESC, refund_id DESC LIMIT :size OFFSET :offset",
                args,
                BeanPropertyRowMapper.newInstance(TradeRefundDO.class));
        return new PageResult<>(
                rows.stream().map(this::read).toList(), count(from, args), filter.page(), filter.size());
    }

    @Override
    public Map<String, TradeLocation> locations(String payee, Set<String> orderIds) {
        if (orderIds.isEmpty()) return Map.of();
        var args = new MapSqlParameterSource("ids", orderIds);
        String scope = "";
        if (payee != null) {
            scope = " AND o.payee_merchant_id = :payee";
            args.addValue("payee", payee);
        }
        var result = new HashMap<String, TradeLocation>();
        jdbc.query("""
                SELECT o.order_id, o.store_id, o.store_code, o.store_name, o.merchant_code, o.merchant_name,
                       o.routing_profile_ref, ARRAY(
                           SELECT DISTINCT p.binding_revision_id FROM realtime_trade_payment_projection p
                           WHERE p.order_id=o.order_id AND p.payee_merchant_id=o.payee_merchant_id
                             AND p.binding_revision_id IS NOT NULL ORDER BY p.binding_revision_id
                       ) AS bindings
                FROM realtime_trade_order_projection o WHERE o.order_id IN (:ids)
                """ + scope, args, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            result.put(
                    rs.getString("order_id"),
                    new TradeLocation(
                            rs.getString("store_id"),
                            rs.getString("store_code"),
                            rs.getString("store_name"),
                            rs.getString("merchant_code"),
                            rs.getString("merchant_name"),
                            rs.getString("routing_profile_ref"),
                            java.util.List.of((String[]) rs.getArray("bindings").getArray())));
        });
        return result;
    }

    private static MapSqlParameterSource pageArgs(TradePageFilter filter) {
        return new MapSqlParameterSource()
                .addValue("size", filter.size())
                .addValue("offset", (long) (filter.page() - 1) * filter.size());
    }

    private static StringBuilder commonFilter(TradePageFilter filter, MapSqlParameterSource args) {
        var where = new StringBuilder(" WHERE 1 = 1");
        if (filter.payeeMerchantId() != null) {
            where.append(" AND payee_merchant_id = :payee");
            args.addValue("payee", filter.payeeMerchantId());
        }
        if (filter.storeId() != null) {
            where.append(" AND store_id = :storeId");
            args.addValue("storeId", filter.storeId());
        }
        if (filter.merchantKeyword() != null && !filter.merchantKeyword().isBlank()) {
            where.append(
                    " AND (merchant_code = :mk OR payee_merchant_id = :mk OR strpos(lower(merchant_name), lower(:mk)) > 0)");
            args.addValue("mk", filter.merchantKeyword().trim());
        }
        if (filter.storeKeyword() != null && !filter.storeKeyword().isBlank()) {
            where.append(" AND (store_code = :sk OR store_id = :sk OR strpos(lower(store_name), lower(:sk)) > 0)");
            args.addValue("sk", filter.storeKeyword().trim());
        }
        if (filter.state() != null) {
            where.append(" AND state = :state");
            args.addValue("state", filter.state());
        }
        if (filter.createdFrom() != null) {
            where.append(" AND business_created_at >= :fromTime");
            args.addValue("fromTime", filter.createdFrom());
        }
        if (filter.createdTo() != null) {
            where.append(" AND business_created_at < :toTime");
            args.addValue("toTime", filter.createdTo());
        }
        return where;
    }

    private long count(String from, MapSqlParameterSource args) {
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + from, args, Long.class);
        return total == null ? 0 : total;
    }
}
