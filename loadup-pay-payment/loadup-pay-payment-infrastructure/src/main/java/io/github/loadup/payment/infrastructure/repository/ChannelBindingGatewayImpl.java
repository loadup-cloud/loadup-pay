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
import io.github.loadup.components.database.TransactionGuard;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.app.port.ChannelBindingCodec;
import io.github.loadup.payment.app.port.PaymentWriteConflictException;
import io.github.loadup.payment.client.enums.ChannelBindingState;
import io.github.loadup.payment.domain.gateway.ChannelBindingGateway;
import io.github.loadup.payment.domain.gateway.ChannelBindingManagementGateway;
import io.github.loadup.payment.domain.model.ChannelBindingChangeReceipt;
import io.github.loadup.payment.domain.model.ChannelMerchantBinding;
import io.github.loadup.payment.domain.model.RoutableChannelBinding;
import io.github.loadup.payment.domain.model.StoredChannelBindingRevision;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import io.github.loadup.payment.infrastructure.converter.ChannelBindingStorageConverter;
import io.github.loadup.payment.infrastructure.dataobject.ChannelBindingChangeReceiptDO;
import io.github.loadup.payment.infrastructure.dataobject.ChannelBindingRevisionDO;
import io.github.loadup.payment.infrastructure.dataobject.ChannelMerchantBindingDO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** MyBatis-backed implementation of channel binding management and lookup. */
@Repository
public class ChannelBindingGatewayImpl implements ChannelBindingManagementGateway, ChannelBindingGateway {
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final ChannelBindingStorageConverter converter;
    private final ChannelBindingCodec codec;

    public ChannelBindingGatewayImpl(
            NamedParameterJdbcTemplate jdbc,
            ChannelBindingStorageConverter converter,
            ChannelBindingCodec codec,
            Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.converter = converter;
        this.codec = codec;
    }

    private ChannelMerchantBindingDO headRow(String payee, String code, boolean lock) {
        var args = new MapSqlParameterSource().addValue("payee", payee).addValue("code", code);
        return jdbc
                .query(
                        """
                            SELECT id, created_at, updated_at, payee_merchant_id, binding_code, channel, access_mode,
                                   state, current_revision_id, current_revision, priority, row_version
                            FROM payment_channel_merchant_binding WHERE payee_merchant_id = :payee
                                AND binding_code = :code
                            """ + (lock ? " FOR UPDATE" : ""),
                        args,
                        BeanPropertyRowMapper.newInstance(ChannelMerchantBindingDO.class))
                .stream()
                .findFirst()
                .orElse(null);
    }

    @Override
    public Optional<ChannelMerchantBinding> find(String payee, String code) {
        return head(headRow(payee, code, false));
    }

    @Override
    public Optional<ChannelMerchantBinding> lock(String payee, String code) {
        requireTransaction();
        return head(headRow(payee, code, true));
    }

    private Optional<ChannelMerchantBinding> head(ChannelMerchantBindingDO row) {
        try {
            return Optional.ofNullable(row).map(converter::toHead);
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public Optional<StoredChannelBindingRevision> revision(String revisionId) {
        if (revisionId == null) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var args = new MapSqlParameterSource().addValue("id", revisionId);
        var row = jdbc.query("""
            SELECT id, created_at, updated_at, binding_id, revision, payee_merchant_id, channel, access_mode,
                   account_scope_hash, credential_reference, credential_version, identity_payload, identity_hash,
                   payment_code_enabled, jsapi_enabled, h5_enabled, qr_code_enabled, caller_service_id, published_at
            FROM payment_channel_binding_revision WHERE id = :id
            """, args, BeanPropertyRowMapper.newInstance(ChannelBindingRevisionDO.class)).stream()
                .findFirst()
                .orElse(null);
        if (row == null) {
            return Optional.empty();
        }
        try {
            var identity = codec.decodeIdentity(row.getIdentityPayload(), row.getIdentityHash());
            var capabilities = EnumSet.noneOf(PaymentMethod.class);
            capability(capabilities, PaymentMethod.PAYMENT_CODE, row.getPaymentCodeEnabled());
            capability(capabilities, PaymentMethod.JSAPI, row.getJsapiEnabled());
            capability(capabilities, PaymentMethod.QR_CODE, row.getQrCodeEnabled());
            capability(capabilities, PaymentMethod.H5, row.getH5Enabled());
            var binding = converter.toBinding(row, identity, capabilities);
            if (!binding.accountScopeHash().equals(codec.accountScopeHash(binding.channel(), identity))) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return Optional.of(converter.toRevision(row, binding));
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    private void capability(Set<PaymentMethod> methods, PaymentMethod method, Boolean enabled) {
        if (enabled == null) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        if (enabled) {
            methods.add(method);
        }
    }

    @Override
    public Optional<ChannelBindingRevision> findRevision(String revisionId) {
        return revision(revisionId).map(StoredChannelBindingRevision::binding);
    }

    @Override
    public List<RoutableChannelBinding> lockActive(
            String payee, PaymentBrand channel, Set<AccessMode> allowedModes, PaymentMethod method) {
        requireTransaction();
        if (allowedModes.isEmpty()) {
            return List.of();
        }
        var args = new MapSqlParameterSource()
                .addValue("payee", payee)
                .addValue("channel", channel.name())
                .addValue("modes", allowedModes.stream().map(Enum::name).toList());
        var rows = jdbc.query("""
            SELECT id, created_at, updated_at, payee_merchant_id, binding_code, channel, access_mode,
                   state, current_revision_id, current_revision, priority, row_version
            FROM payment_channel_merchant_binding WHERE payee_merchant_id = :payee
                AND channel = :channel AND access_mode IN (:modes) AND state = 'ACTIVE'
            ORDER BY id ASC FOR UPDATE
            """, args, BeanPropertyRowMapper.newInstance(ChannelMerchantBindingDO.class));
        var candidates = new ArrayList<RoutableChannelBinding>();
        for (var row : rows) {
            var head = head(row).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            var revision = revision(head.currentRevisionId()).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            final RoutableChannelBinding candidate;
            try {
                candidate = new RoutableChannelBinding(head, revision);
            } catch (RuntimeException corrupt) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            if (revision.binding().capabilities().contains(method)) {
                candidates.add(candidate);
            }
        }
        candidates.sort(Comparator.comparingInt(
                        (RoutableChannelBinding candidate) -> candidate.head().priority())
                .thenComparing(candidate -> candidate.head().id()));
        return List.copyOf(candidates);
    }

    @Override
    public Optional<ChannelBindingChangeReceipt> receipt(String bindingId, String key) {
        var args = new MapSqlParameterSource().addValue("binding", bindingId).addValue("key", key);
        var row = jdbc.query("""
            SELECT id, created_at, updated_at, binding_id, kind, request_key, request_digest, caller_service_id,
                   binding_revision_id, revision, state, applied_version, applied_at
            FROM payment_channel_binding_change_receipt WHERE binding_id = :binding
                AND request_key = :key
            """, args, BeanPropertyRowMapper.newInstance(ChannelBindingChangeReceiptDO.class)).stream()
                .findFirst()
                .orElse(null);
        try {
            return Optional.ofNullable(row).map(converter::toReceipt);
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public void insertHead(ChannelMerchantBinding head) {
        requireTransaction();
        if (head.state() != ChannelBindingState.ACTIVE || head.rowVersion() != 1 || head.currentRevision() != 1) {
            throw new CommonException(INVALID_STATE);
        }
        var row = converter.toHeadDO(head);
        var now = LocalDateTime.now(clock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = JdbcInsert.ifAbsent(
                jdbc, "uk_payment_channel_merchant_binding_code", """
            INSERT INTO payment_channel_merchant_binding (id, created_at, updated_at, payee_merchant_id,
                binding_code, channel, access_mode, state, current_revision_id, current_revision, priority, row_version)
            VALUES (:id, :createdAt, :updatedAt, :payeeMerchantId, :bindingCode, :channel,
                :accessMode, :state, :currentRevisionId, :currentRevision, :priority, :rowVersion)
            """, new BeanPropertySqlParameterSource(row));
        if (count == 0) {
            throw new PaymentWriteConflictException("Channel binding business key already exists");
        }
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public void updateHead(ChannelMerchantBinding head, long expectedVersion) {
        requireTransaction();
        if (head.rowVersion() != Math.incrementExact(expectedVersion) || head.state() == ChannelBindingState.INIT) {
            throw new CommonException(INVALID_STATE);
        }
        var patch = converter.toHeadPatch(head);
        var args = new MapSqlParameterSource()
                .addValue("payee", head.payeeMerchantId())
                .addValue("code", head.bindingCode())
                .addValue("id", head.id())
                .addValue("channel", head.channel().name())
                .addValue("mode", head.accessMode().name())
                .addValue("expectedVersion", expectedVersion)
                .addValue("state", patch.getState())
                .addValue("revisionId", patch.getCurrentRevisionId())
                .addValue("revision", patch.getCurrentRevision())
                .addValue("priority", patch.getPriority())
                .addValue("version", patch.getRowVersion())
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE payment_channel_merchant_binding SET state = :state, current_revision_id = :revisionId,
                current_revision = :revision, priority = :priority, row_version = :version, updated_at = :updated
            WHERE payee_merchant_id = :payee AND binding_code = :code AND id = :id
                AND channel = :channel AND access_mode = :mode AND row_version = :expectedVersion
            """, args);
        if (changed != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public void insertRevision(StoredChannelBindingRevision value) {
        requireTransaction();
        String payload = codec.encodeIdentity(value.binding().identity());
        if (!codec.checksum(payload).equals(value.identityHash())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var row = converter.toRevisionDO(value, payload);
        var now = LocalDateTime.now(clock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = JdbcInsert.ifAbsent(
                jdbc, "uk_payment_channel_binding_revision_number", """
            INSERT INTO payment_channel_binding_revision (id, created_at, updated_at, binding_id, revision,
                payee_merchant_id, channel, access_mode, account_scope_hash, credential_reference, credential_version,
                identity_payload, identity_hash, payment_code_enabled, jsapi_enabled, h5_enabled, qr_code_enabled, caller_service_id, published_at)
            VALUES (:id, :createdAt, :updatedAt, :bindingId, :revision, :payeeMerchantId, :channel,
                :accessMode, :accountScopeHash, :credentialReference, :credentialVersion, :identityPayload, :identityHash,
                :paymentCodeEnabled, :jsapiEnabled, :h5Enabled, :qrCodeEnabled, :callerServiceId, :publishedAt)
            """, new BeanPropertySqlParameterSource(row));
        if (count == 0) {
            throw new PaymentWriteConflictException("Channel binding revision already exists");
        }
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public void insertReceipt(ChannelBindingChangeReceipt receipt) {
        requireTransaction();
        var row = converter.toReceiptDO(receipt);
        var now = LocalDateTime.now(clock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int count = JdbcInsert.ifAbsent(
                jdbc,
                "uk_payment_channel_binding_change_receipt_request",
                """
            INSERT INTO payment_channel_binding_change_receipt (id, created_at, updated_at, binding_id, kind,
                request_key, request_digest, caller_service_id, binding_revision_id, revision, state, applied_version, applied_at)
            VALUES (:id, :createdAt, :updatedAt, :bindingId, :kind, :requestKey, :requestDigest,
                :callerServiceId, :bindingRevisionId, :revision, :state, :appliedVersion, :appliedAt)
            """,
                new BeanPropertySqlParameterSource(row));
        if (count == 0) {
            throw new PaymentWriteConflictException("Channel binding change already exists");
        }
        if (count != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    private void requireTransaction() {
        TransactionGuard.requireWritable(jdbc, INVALID_STATE);
    }

    @Override
    public List<Summary> summaries(String merchant, String after) {
        return jdbc.query(
                """
                SELECT b.id,b.payee_merchant_id,b.binding_code,b.channel,b.access_mode,b.state,
                       b.current_revision_id,b.current_revision,b.priority,b.row_version,
                       r.payment_code_enabled,r.jsapi_enabled,r.h5_enabled,r.qr_code_enabled
                FROM payment_channel_merchant_binding b
                JOIN payment_channel_binding_revision r ON r.id=b.current_revision_id
                  AND r.binding_id=b.id AND r.revision=b.current_revision AND r.payee_merchant_id=b.payee_merchant_id
                  AND r.channel=b.channel AND r.access_mode=b.access_mode
                WHERE b.payee_merchant_id=:merchant AND b.binding_code>:after
                ORDER BY b.binding_code LIMIT 50
                """, new MapSqlParameterSource("merchant", merchant).addValue("after", after), (rs, index) -> {
                    var head = new ChannelMerchantBinding(
                            rs.getString("id"),
                            rs.getString("payee_merchant_id"),
                            rs.getString("binding_code"),
                            PaymentBrand.valueOf(rs.getString("channel")),
                            AccessMode.valueOf(rs.getString("access_mode")),
                            ChannelBindingState.valueOf(rs.getString("state")),
                            rs.getString("current_revision_id"),
                            rs.getInt("current_revision"),
                            rs.getInt("priority"),
                            rs.getLong("row_version"));
                    var methods = EnumSet.noneOf(PaymentMethod.class);
                    capability(methods, PaymentMethod.PAYMENT_CODE, rs.getBoolean("payment_code_enabled"));
                    capability(methods, PaymentMethod.JSAPI, rs.getBoolean("jsapi_enabled"));
                    capability(methods, PaymentMethod.H5, rs.getBoolean("h5_enabled"));
                    capability(methods, PaymentMethod.QR_CODE, rs.getBoolean("qr_code_enabled"));
                    return new Summary(head, methods);
                });
    }
}
