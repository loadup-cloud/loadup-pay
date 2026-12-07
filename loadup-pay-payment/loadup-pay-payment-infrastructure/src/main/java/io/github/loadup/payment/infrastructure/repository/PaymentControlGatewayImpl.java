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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.app.port.PaymentWriteConflictException;
import io.github.loadup.payment.domain.gateway.PaymentControlGateway;
import io.github.loadup.payment.domain.model.GateState;
import io.github.loadup.payment.domain.model.PaymentChildrenStatus;
import io.github.loadup.payment.domain.model.PaymentControlReceipt;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.domain.model.StoredPaymentGate;
import io.github.loadup.payment.infrastructure.converter.PaymentAcceptanceStorageConverter;
import io.github.loadup.payment.infrastructure.converter.PaymentControlStorageConverter;
import io.github.loadup.payment.infrastructure.dataobject.PaymentControlReceiptDO;
import io.github.loadup.payment.infrastructure.dataobject.PaymentOrderDO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** MyBatis-backed implementation of the payment control gateway. */
@Repository
public class PaymentControlGatewayImpl implements PaymentControlGateway {
    private static final String PAYMENT_COLUMNS = "id, created_at, updated_at, order_id, allocation_id, admission_id,"
            + " payee_merchant_id, amount_minor, currency, request_digest, caller_service_id, state, active_attempt_id,"
            + " successful_attempt_id, limit_operation_id, initiated_at, first_unknown_at, succeeded_at,"
            + " terminal_evidence_id, intent_payload, payload_hash, row_version";
    private final JdbcClient queries;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock databaseClock;
    private final PaymentAcceptanceStorageConverter converter;
    private final PaymentControlStorageConverter receiptConverter;
    private final PaymentAcceptanceCodec codec;
    private final Clock clock;

    public PaymentControlGatewayImpl(
            NamedParameterJdbcTemplate jdbc,
            PaymentAcceptanceStorageConverter converter,
            PaymentControlStorageConverter receiptConverter,
            PaymentAcceptanceCodec codec,
            Clock clock,
            Clock databaseClock) {
        this.jdbc = jdbc;
        this.queries = JdbcClient.create(jdbc);

        this.databaseClock = databaseClock;
        this.converter = converter;
        this.receiptConverter = receiptConverter;
        this.codec = codec;
        this.clock = clock;
    }

    @Override
    public Optional<StoredPaymentAcceptance> lockPayment(String paymentId) {
        gateTransaction();
        var args = new MapSqlParameterSource().addValue("id", paymentId);
        var row = jdbc
                .query(
                        "SELECT "
                                + PAYMENT_COLUMNS
                                + " FROM payment_order WHERE "
                                + "id = :id AND deleted = FALSE FOR UPDATE",
                        args,
                        BeanPropertyRowMapper.newInstance(PaymentOrderDO.class))
                .stream()
                .findFirst()
                .orElse(null);
        if (row == null) {
            return Optional.empty();
        }
        try {
            var stored = converter.toStored(row, converter.toPayment(row));
            codec.decode(stored);
            return Optional.of(stored);
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public void updatePayment(StoredPaymentAcceptance value, long expectedVersion) {
        gateTransaction();
        if (value.payment().version() <= expectedVersion) {
            throw new CommonException(INVALID_STATE);
        }
        LocalDateTime firstUnknownAt = null;
        if (value.payment().state() == PaymentState.UNKNOWN || value.payment().state() == PaymentState.CLOSING) {
            // The caller holds the financial locks; the version predicate also rejects stale patches.
            var query = new MapSqlParameterSource()
                    .addValue("id", value.payment().id())
                    .addValue("version", expectedVersion);
            var row = jdbc
                    .query(
                            "SELECT id, first_unknown_at FROM payment_order WHERE "
                                    + "id = :id AND row_version = :version AND deleted = FALSE",
                            query,
                            BeanPropertyRowMapper.newInstance(PaymentOrderDO.class))
                    .stream()
                    .findFirst()
                    .orElse(null);
            if (row == null) {
                throw new CommonException(CONCURRENT_UPDATE);
            }
            firstUnknownAt = row.getFirstUnknownAt() == null
                    ? LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS)
                    : row.getFirstUnknownAt();
        }
        var row = converter.toPaymentPatch(value, firstUnknownAt);
        var args = new MapSqlParameterSource()
                .addValue("id", value.payment().id())
                .addValue("expected", expectedVersion)
                .addValue("state", row.getState())
                .addValue("active", row.getActiveAttemptId())
                .addValue("success", row.getSuccessfulAttemptId())
                .addValue("unknown", row.getFirstUnknownAt())
                .addValue("evidence", row.getTerminalEvidenceId())
                .addValue("version", row.getRowVersion())
                .addValue("updated", LocalDateTime.now(databaseClock));
        int changed = jdbc.update("""
            UPDATE payment_order SET state = :state, active_attempt_id = COALESCE(:active, active_attempt_id),
                successful_attempt_id = COALESCE(:success, successful_attempt_id),
                first_unknown_at = COALESCE(:unknown, first_unknown_at), terminal_evidence_id = COALESCE(:evidence, terminal_evidence_id),
                row_version = :version, updated_at = :updated
            WHERE id = :id AND row_version = :expected AND deleted = FALSE
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public void updateParent(StoredPaymentGate value, long expectedVersion) {
        gateTransaction();
        checkGateVersion(value, expectedVersion);
        var args = new MapSqlParameterSource()
                .addValue("id", value.id())
                .addValue("orderId", value.gate().orderId())
                .addValue("epoch", value.gate().fenceEpoch())
                .addValue("version", value.rowVersion())
                .addValue("expected", expectedVersion)
                .addValue("updated", LocalDateTime.now(databaseClock));
        int changed = jdbc.update("""
            UPDATE payment_parent_gate SET state = 'FENCED', close_epoch = :epoch, row_version = :version, updated_at = :updated
            WHERE id = :id AND order_id = :orderId AND row_version = :expected AND deleted = FALSE
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public void updateGate(StoredPaymentGate value, long expectedVersion) {
        gateTransaction();
        checkGateVersion(value, expectedVersion);
        var args = new MapSqlParameterSource()
                .addValue("id", value.id())
                .addValue("payment", value.gate().paymentId())
                .addValue("epoch", value.gate().fenceEpoch())
                .addValue("version", value.rowVersion())
                .addValue("expected", expectedVersion)
                .addValue("updated", LocalDateTime.now(databaseClock));
        int changed = jdbc.update("""
            UPDATE payment_gate SET state = 'FENCED', fence_epoch = :epoch, row_version = :version, updated_at = :updated
            WHERE id = :id AND payment_id = :payment AND row_version = :expected AND deleted = FALSE
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    private void checkGateVersion(StoredPaymentGate value, long expectedVersion) {
        if (value.rowVersion() != Math.incrementExact(expectedVersion)
                || value.gate().state() != GateState.FENCED) {
            throw new CommonException(INVALID_STATE);
        }
    }

    @Override
    public Optional<PaymentControlReceipt> findReceipt(String kind, String targetId, String requestKey) {
        return receipt(queries.sql("""
            SELECT * FROM payment_control_receipt
            WHERE deleted = FALSE AND kind = :kind AND target_id = :target_id AND request_key = :request_key
            """)
                .param("kind", kind)
                .param("target_id", targetId)
                .param("request_key", requestKey)
                .query(PaymentControlReceiptDO.class)
                .optional()
                .orElse(null));
    }

    @Override
    public Optional<PaymentControlReceipt> findNoCollectionReceipt(String paymentId) {
        return receipt(queries.sql("""
            SELECT * FROM payment_control_receipt
            WHERE deleted = FALSE AND kind = :kind AND target_id = :target_id
            AND no_collection_evidence_id IS NOT NULL ORDER BY id LIMIT 1
            """)
                .param("kind", "PAYMENT_CLOSE")
                .param("target_id", paymentId)
                .query(PaymentControlReceiptDO.class)
                .optional()
                .orElse(null));
    }

    private Optional<PaymentControlReceipt> receipt(PaymentControlReceiptDO row) {
        try {
            return Optional.ofNullable(row).map(receiptConverter::toReceipt);
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public void insertReceipt(PaymentControlReceipt value) {
        gateTransaction();
        var row = receiptConverter.toReceiptDO(value);
        var now = LocalDateTime.now(databaseClock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = JdbcInsert.ifAbsent(jdbc, "uk_control_request", """
            INSERT INTO payment_control_receipt (id, created_at, updated_at, deleted, kind, target_id,
                order_id, payee_merchant_id, caller_service_id, request_key, request_digest, requested_epoch,
                reason_code, no_collection_evidence_id)
            VALUES (:id, :createdAt, :updatedAt, FALSE, :kind, :targetId, :orderId, :payeeMerchantId,
                :callerServiceId, :requestKey, :requestDigest, :requestedEpoch, :reasonCode, :noCollectionEvidenceId)
            """, new BeanPropertySqlParameterSource(row));
        if (count == 0) {
            throw new PaymentWriteConflictException("Payment control request already exists");
        }
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public PaymentChildrenStatus childrenStatus(String orderId) {
        gateTransaction();
        var args = new MapSqlParameterSource().addValue("order", orderId);
        return jdbc.queryForObject(
                """
                SELECT COUNT(CASE WHEN state IN ('INIT', 'PROCESSING', 'UNKNOWN', 'CLOSING') THEN 1 END) AS active,
                    COUNT(CASE WHEN state IN ('SUCCEEDED', 'FAILED', 'CLOSED') AND terminal_evidence_id IS NULL THEN 1 END) AS missing_proof,
                    COUNT(CASE WHEN state IN ('PROCESSING', 'UNKNOWN', 'CLOSING') AND active_attempt_id IS NOT NULL THEN 1 END) AS uncertain
                FROM payment_order WHERE order_id = :order AND deleted = FALSE
                """,
                args,
                (rs, index) -> new PaymentChildrenStatus(
                        Math.addExact(rs.getLong("active"), rs.getLong("missing_proof")),
                        Math.addExact(rs.getLong("uncertain"), rs.getLong("missing_proof"))));
    }

    private void gateTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
    }
}
