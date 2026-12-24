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
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.payment.app.port.PaymentWriteConflictException;
import io.github.loadup.payment.domain.gateway.RefundResultGateway;
import io.github.loadup.payment.domain.model.RefundChannelReceipt;
import io.github.loadup.payment.domain.model.RefundResultAnomaly;
import io.github.loadup.payment.domain.model.RefundTransactionClaim;
import io.github.loadup.payment.execution.model.RefundObservation;
import io.github.loadup.payment.infrastructure.converter.RefundResultStorageConverter;
import io.github.loadup.payment.infrastructure.dataobject.RefundChannelReceiptDO;
import io.github.loadup.payment.infrastructure.dataobject.RefundTransactionClaimDO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** MyBatis-backed implementation of the refund result gateway. */
@Repository
public class RefundResultGatewayImpl implements RefundResultGateway {
    private static final String CLAIM_COLUMNS = "id, created_at, updated_at, refund_id, payment_id, attempt_id, "
            + "channel, binding_revision_id, account_scope_hash, channel_request_no, original_channel_transaction_no, "
            + "channel_refund_no, amount_minor, currency, channel_refund_transaction_no, succeeded_at, receipt_id";
    private final JdbcClient queries;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock databaseClock;
    private final RefundResultStorageConverter converter;

    public RefundResultGatewayImpl(
            NamedParameterJdbcTemplate jdbc, RefundResultStorageConverter converter, Clock databaseClock) {
        this.jdbc = jdbc;
        this.queries = JdbcClient.create(jdbc);

        this.databaseClock = databaseClock;
        this.converter = converter;
    }

    @Override
    public Optional<RefundChannelReceipt> receipt(String refundId, RefundObservation.Source source, String key) {
        var args = new MapSqlParameterSource()
                .addValue("refund", refundId)
                .addValue("source", source.name())
                .addValue("key", key);
        var row = jdbc.query("""
            SELECT id, created_at, updated_at, refund_id, source, receipt_key, facts_digest,
                   source_digest, observation_payload, disposition, reason_code, received_at FROM payment_refund_channel_receipt
            WHERE refund_id = :refund AND source = :source AND receipt_key = :key
            """, args, BeanPropertyRowMapper.newInstance(RefundChannelReceiptDO.class)).stream()
                .findFirst()
                .orElse(null);
        return row == null ? Optional.empty() : Optional.of(read(() -> converter.toReceipt(row)));
    }

    @Override
    public List<RefundChannelReceipt> evidence(String refundId, Set<String> keys) {
        writable();
        var args = new MapSqlParameterSource().addValue("refund", refundId).addValue("keys", keys);
        return jdbc.query("""
            SELECT id, created_at, updated_at, refund_id, source, receipt_key, facts_digest,
                   source_digest, observation_payload, disposition, reason_code, received_at
            FROM payment_refund_channel_receipt
            WHERE refund_id = :refund AND source IN ('CALLBACK', 'QUERY_RESPONSE', 'SUBMIT_RESPONSE') AND receipt_key IN (:keys)
            """, args, BeanPropertyRowMapper.newInstance(RefundChannelReceiptDO.class)).stream()
                .map(row -> read(() -> converter.toReceipt(row)))
                .toList();
    }

    @Override
    public void insertReceipt(RefundChannelReceipt receipt) {
        writable();
        if (jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
        var row = converter.toReceiptDO(receipt);
        var now = LocalDateTime.now(databaseClock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = JdbcInsert.ifAbsent(
                jdbc, "uk_payment_refund_channel_receipt_source_key", """
                    INSERT INTO payment_refund_channel_receipt (id, created_at, updated_at, refund_id, source,
                        receipt_key, facts_digest, source_digest, observation_payload, disposition, reason_code, received_at)
                    VALUES (:id, :createdAt, :updatedAt, :refundId, :source, :receiptKey, :factsDigest,
                        :sourceDigest, :observationPayload, :disposition, :reasonCode, :receivedAt)
                    """, new BeanPropertySqlParameterSource(row));
        if (count == 0) {
            throw new PaymentWriteConflictException("Refund channel receipt already exists");
        }
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public void recordAnomaly(RefundResultAnomaly value) {
        writable();
        if (jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
        var row = converter.toAnomalyDO(value);
        var now = LocalDateTime.now(databaseClock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = JdbcInsert.ifAbsent(
                jdbc,
                "uk_payment_refund_result_anomaly_receipt_facts_reason",
                """
            INSERT INTO payment_refund_result_anomaly (id, created_at, updated_at, refund_id,
                receipt_id, reason_code, facts_digest, observation_payload, received_at)
            VALUES (:id, :createdAt, :updatedAt, :refundId, :receiptId, :reasonCode,
                :factsDigest, :observationPayload, :receivedAt)
            """,
                new BeanPropertySqlParameterSource(row));
        if (count != 0 && count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public Optional<RefundTransactionClaim> transaction(PaymentBrand channel, String scope, String number) {
        writable();
        // One exact immutable financial key must see aliases across tenants. Never expose this lookup
        // as an API.
        var row = queries.sql("""
            SELECT * FROM payment_refund_transaction_claim
            WHERE channel = :channel AND account_scope_hash = :account_scope_hash
            AND channel_refund_transaction_no = :channel_refund_transaction_no
            """)
                .param("channel", channel.name())
                .param("account_scope_hash", scope)
                .param("channel_refund_transaction_no", number)
                .query(RefundTransactionClaimDO.class)
                .optional()
                .orElse(null);
        return claim(row);
    }

    @Override
    public Optional<RefundTransactionClaim> claim(String refundId) {
        var row = queries.sql("SELECT * FROM payment_refund_transaction_claim WHERE refund_id = :refund_id")
                .param("refund_id", refundId)
                .query(RefundTransactionClaimDO.class)
                .optional()
                .orElse(null);
        return claim(row);
    }

    private Optional<RefundTransactionClaim> claim(RefundTransactionClaimDO row) {
        return row == null
                ? Optional.empty()
                : Optional.of(read(() -> converter.toClaim(row, converter.toIdentity(row))));
    }

    @Override
    public void insertClaim(RefundTransactionClaim value) {
        writable();
        if (jdbc.getJdbcTemplate().getDataSource() == null
                || !TransactionSynchronizationManager.hasResource(
                        jdbc.getJdbcTemplate().getDataSource())) {
            throw new CommonException(INVALID_STATE);
        }
        var row = converter.toClaimDO(value);
        var now = LocalDateTime.now(databaseClock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = jdbc.update("""
            INSERT INTO payment_refund_transaction_claim (id, created_at, updated_at, refund_id, payment_id,
                attempt_id, channel, binding_revision_id, account_scope_hash, channel_request_no, original_channel_transaction_no,
                channel_refund_no, amount_minor, currency, channel_refund_transaction_no, succeeded_at, receipt_id)
            VALUES (:id, :createdAt, :updatedAt, :refundId, :paymentId, :attemptId, :channel,
                :bindingRevisionId, :accountScopeHash, :channelRequestNo, :originalChannelTransactionNo, :channelRefundNo,
                :amountMinor, :currency, :channelRefundTransactionNo, :succeededAt, :receiptId)
            """, new BeanPropertySqlParameterSource(row));
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    private void writable() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new CommonException(INVALID_STATE);
        }
    }

    private <T> T read(Supplier<T> action) {
        try {
            return action.get();
        } catch (CommonException | DataAccessException failure) {
            throw failure;
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }
}
