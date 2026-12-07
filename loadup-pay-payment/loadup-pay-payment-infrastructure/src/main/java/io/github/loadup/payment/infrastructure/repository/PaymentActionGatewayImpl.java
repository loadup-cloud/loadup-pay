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
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.payment.domain.gateway.PaymentActionGateway;
import io.github.loadup.payment.domain.model.PaymentActionSource;
import io.github.loadup.payment.domain.model.StoredPaymentAction;
import io.github.loadup.payment.execution.codec.ChannelActionCodec;
import io.github.loadup.payment.execution.model.ChannelPaymentAction;
import io.github.loadup.payment.infrastructure.converter.PaymentActionStorageConverter;
import io.github.loadup.payment.infrastructure.dataobject.PaymentActionDO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** MyBatis-backed implementation of the payment action gateway. */
@Repository
public class PaymentActionGatewayImpl implements PaymentActionGateway {
    private static final int MAX_PAYLOAD_LENGTH = 8192;

    private final JdbcClient queries;
    private final NamedParameterJdbcTemplate jdbc;
    private final PaymentActionStorageConverter converter;
    private final ChannelActionCodec codec;
    private final Clock clock;

    public PaymentActionGatewayImpl(
            NamedParameterJdbcTemplate jdbc,
            PaymentActionStorageConverter converter,
            ChannelActionCodec codec,
            Clock clock) {
        this.jdbc = jdbc;
        this.queries = JdbcClient.create(jdbc);

        this.converter = converter;
        this.codec = codec;
        this.clock = clock;
    }

    @Override
    public Optional<StoredPaymentAction> find(String attemptId) {
        var row = queries.sql("SELECT * FROM payment_action WHERE deleted = FALSE AND id = :id")
                .param("id", attemptId)
                .query(PaymentActionDO.class)
                .optional()
                .orElse(null);
        if (row == null) {
            return Optional.empty();
        }
        try {
            if (row.getActionPayload() == null
                    || row.getActionPayload().length() > MAX_PAYLOAD_LENGTH
                    || row.getIssuedAt() == null
                    || row.getExpiresAt() == null
                    || !row.getExpiresAt().isAfter(row.getIssuedAt())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            ChannelPaymentAction action =
                    codec.decode(row.getActionKind(), row.getActionPayload(), row.getPayloadHash());
            if (action == null || !BusinessTime.local(action.expiresAt()).equals(row.getExpiresAt())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var value = converter.toDomain(row, action);
            if (value.source() == PaymentActionSource.LOCAL_SIGNED
                    && !value.sourceDigest().equals(row.getPayloadHash())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return Optional.of(value);
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public void insert(StoredPaymentAction value) {
        writable();
        if (value == null) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        PaymentActionDO row;
        try {
            var expiresAt = BusinessTime.local(value.action().expiresAt());
            if (!expiresAt.isAfter(value.issuedAt())) {
                throw new CommonException(INVALID_ARGUMENT);
            }
            String kind = codec.kind(value.action());
            String payload = codec.encode(value.action());
            if (kind == null || kind.isBlank() || payload == null || payload.length() > MAX_PAYLOAD_LENGTH) {
                throw new CommonException(INVALID_ARGUMENT);
            }
            String payloadHash = codec.checksum(payload);
            if (payloadHash == null || !payloadHash.matches("[0-9a-f]{64}")) {
                throw new CommonException(INVALID_ARGUMENT);
            }
            if (value.source() == PaymentActionSource.LOCAL_SIGNED
                    && !value.sourceDigest().equals(payloadHash)) {
                throw new CommonException(INVALID_ARGUMENT);
            }
            row = converter.toDO(value, kind, payload, payloadHash, expiresAt);
        } catch (CommonException failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        var now = LocalDateTime.now(clock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = jdbc.update("""
            INSERT INTO payment_action (id, created_at, updated_at, deleted, payment_id, channel,
                binding_revision_id, account_scope_hash, channel_request_no, amount_minor, currency, execution_epoch,
                source, receipt_id, source_digest, issued_at, expires_at, action_kind, action_payload, payload_hash)
            VALUES (:id, :createdAt, :updatedAt, FALSE, :paymentId, :channel, :bindingRevisionId,
                :accountScopeHash, :channelRequestNo, :amountMinor, :currency, :executionEpoch, :source, :receiptId,
                :sourceDigest, :issuedAt, :expiresAt, :actionKind, :actionPayload, :payloadHash)
            """, new BeanPropertySqlParameterSource(row));
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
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
