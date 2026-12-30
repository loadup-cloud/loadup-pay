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
package io.github.loadup.merchantcenter.contract.infrastructure.repository;

import io.github.loadup.commons.domain.PageResult;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.contracts.commercial.error.ContractResultCodeEnum;
import io.github.loadup.merchantcenter.contract.domain.gateway.MerchantContractGateway;
import io.github.loadup.merchantcenter.contract.domain.gateway.RequestKeyConflictException;
import io.github.loadup.merchantcenter.contract.domain.model.ContractRecord;
import io.github.loadup.merchantcenter.contract.domain.model.ContractRevisionRecord;
import io.github.loadup.merchantcenter.contract.domain.model.ContractStatus;
import io.github.loadup.merchantcenter.contract.infrastructure.dataobject.ContractRevisionRow;
import io.github.loadup.merchantcenter.contract.infrastructure.dataobject.MerchantContractRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** JDBC-backed implementation of the merchant contract gateway. */
@Repository
public class MerchantContractGatewayImpl implements MerchantContractGateway {
    private final JdbcClient queries;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public MerchantContractGatewayImpl(NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.queries = JdbcClient.create(jdbc);

        this.clock = clock;
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) {
            throw new CommonException(ContractResultCodeEnum.MERCHANT_LOOKUP_ID_REQUIRED);
        }
        return value;
    }

    private static ContractRecord toContract(MerchantContractRow row) {
        return new ContractRecord(
                row.getId(),
                row.getMerchantId(),
                row.getProductId(),
                row.getPlanVersionId(),
                ContractStatus.valueOf(row.getStatus()),
                row.getGeneration(),
                row.getActiveRevision(),
                row.getRequestKey(),
                row.getRequestDigest(),
                row.getCreatedBy(),
                row.getCreatedAt(),
                row.getUpdatedAt());
    }

    private static ContractRevisionRecord toRevision(ContractRevisionRow row) {
        return new ContractRevisionRecord(
                row.getId(),
                row.getContractId(),
                row.getRevision(),
                row.getPlanVersionId(),
                row.getRequestKey(),
                row.getRequestDigest(),
                row.getSignedBy(),
                row.getSnapshot(),
                row.getSnapshotHash(),
                row.getCreatedAt(),
                row.getUpdatedAt());
    }

    private static ContractRecord contract(ResultSet rs, int row) throws SQLException {
        return new ContractRecord(
                rs.getString("id"),
                rs.getString("merchant_id"),
                rs.getString("product_id"),
                rs.getString("plan_version_id"),
                ContractStatus.valueOf(rs.getString("status")),
                rs.getLong("generation"),
                rs.getInt("active_revision"),
                rs.getString("request_key"),
                rs.getString("request_digest"),
                rs.getString("created_by"),
                rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class));
    }

    private Optional<ContractRecord> find(String condition, MapSqlParameterSource args) {
        return jdbc
                .query(
                        "SELECT * FROM merchant_contract WHERE " + condition,
                        args,
                        MerchantContractGatewayImpl::contract)
                .stream()
                .findFirst();
    }

    @Override
    public Optional<ContractRecord> find(String id) {
        return queries.sql("SELECT * FROM merchant_contract WHERE id = :id")
                .param("id", required(id))
                .query(MerchantContractRow.class)
                .optional()
                .map(MerchantContractGatewayImpl::toContract);
    }

    @Override
    public Optional<ContractRecord> findByProduct(String merchant, String key) {
        return queries.sql("""
            SELECT * FROM merchant_contract
            WHERE merchant_id = :merchant_id AND product_id = :product_id
            """)
                .param("merchant_id", required(merchant))
                .param("product_id", required(key))
                .query(MerchantContractRow.class)
                .optional()
                .map(MerchantContractGatewayImpl::toContract);
    }

    @Override
    public Optional<ContractRecord> lockByProduct(String merchant, String key) {
        return find(
                "merchant_id = :merchant AND product_id = :key FOR UPDATE",
                new MapSqlParameterSource()
                        .addValue("merchant", required(merchant))
                        .addValue("key", required(key)));
    }

    @Override
    public Optional<ContractRecord> findByRequest(String key) {
        return queries.sql("SELECT * FROM merchant_contract WHERE request_key = :request_key")
                .param("request_key", required(key))
                .query(MerchantContractRow.class)
                .optional()
                .map(MerchantContractGatewayImpl::toContract);
    }

    @Override
    public Optional<ContractRevisionRecord> revision(String id, int version) {
        return Optional.ofNullable(queries.sql("""
            SELECT * FROM merchant_contract_revision
            WHERE contract_id = :contract_id AND revision = :revision
            """)
                        .param("contract_id", required(id))
                        .param("revision", version)
                        .query(ContractRevisionRow.class)
                        .optional()
                        .orElse(null))
                .map(MerchantContractGatewayImpl::toRevision);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(ContractRecord record, ContractRevisionRecord revision) {
        if (!required(record.id()).equals(required(revision.contractId()))) {
            throw new IllegalArgumentException("Contract revision must belong to the new contract");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        var args = new MapSqlParameterSource("id", record.id())
                .addValue("merchant", record.merchantId())
                .addValue("scope", record.productId())
                .addValue("plan", record.planVersionId())
                .addValue("status", record.status().name())
                .addValue("generation", record.generation())
                .addValue("key", record.requestKey())
                .addValue("digest", record.requestDigest())
                .addValue("actor", record.createdBy())
                .addValue("created", record.createdAt() == null ? now : record.createdAt())
                .addValue("updated", now);
        int inserted;
        try {
            inserted = JdbcInsert.ifAbsent(jdbc, "uk_merchant_contract_request", """
                INSERT INTO merchant_contract (id, merchant_id, product_id, plan_version_id, status, generation,
                    request_key, request_digest, created_by, created_at, updated_at)
                VALUES (:id, :merchant, :scope, :plan, :status, :generation, :key, :digest, :actor, :created, :updated)
                """, args);
        } catch (DuplicateKeyException failure) {
            if (JdbcInsert.violates(failure, "uk_merchant_contract_product")) {
                // PostgreSQL may report the product constraint before the request constraint.
                // Reconcile the request key only after the transaction has rolled back.
                throw new RequestKeyConflictException(failure);
            }
            throw failure;
        }
        if (inserted == 0) {
            throw new RequestKeyConflictException();
        }
        if (inserted != 1) {
            throw new IllegalStateException("Unexpected contract insert count");
        }
        insertRevision(revision, now);
    }

    private void insertRevision(ContractRevisionRecord revision, LocalDateTime now) {
        var rev = new MapSqlParameterSource("id", required(revision.id()))
                .addValue("contract", revision.contractId())
                .addValue("revision", revision.revision())
                .addValue("plan", revision.planVersionId())
                .addValue("key", revision.requestKey())
                .addValue("digest", revision.requestDigest())
                .addValue("actor", revision.signedBy())
                .addValue("snapshot", revision.snapshot())
                .addValue("hash", revision.snapshotHash())
                .addValue("created", revision.createdAt() == null ? now : revision.createdAt())
                .addValue("updated", now);
        if (jdbc.update("""
            INSERT INTO merchant_contract_revision (id, contract_id, revision, snapshot, snapshot_hash,
                plan_version_id, request_key, request_digest, signed_by, created_at, updated_at)
                VALUES (:id, :contract, :revision, :snapshot, :hash, :plan, :key, :digest, :actor, :created, :updated)
            """, rev) != 1) {
            throw new IllegalStateException("Unexpected contract revision insert count");
        }
    }

    @Override
    public void updateStatus(String id, long generation, ContractStatus status) {
        var args = new MapSqlParameterSource("id", required(id))
                .addValue("generation", generation)
                .addValue("next", Math.addExact(generation, 1))
                .addValue("status", status.name())
                .addValue("updated", LocalDateTime.now(clock));
        int changed = jdbc.update("""
            UPDATE merchant_contract SET status = :status, generation = :next, updated_at = :updated
            WHERE id = :id AND generation = :generation AND status <> 'TERMINATED'
            """, args);
        if (changed != 1) {
            throw new CommonException(ContractResultCodeEnum.CONTRACT_STATE_CHANGED_OR_TERMINATED);
        }
    }

    @Override
    public PageResult<ContractRecord> page(String merchant, int page, int size) {
        var sql = new StringBuilder(" FROM merchant_contract");
        var args = new MapSqlParameterSource();
        if (merchant != null && !merchant.isBlank()) {
            sql.append(" WHERE merchant_id = :merchant");
            args.addValue("merchant", merchant);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + sql, args, Long.class);
        args.addValue("limit", size).addValue("offset", (long) (page - 1) * size);
        var rows = jdbc.query(
                "SELECT *" + sql + " ORDER BY created_at DESC, id ASC LIMIT :limit OFFSET :offset",
                args,
                MerchantContractGatewayImpl::contract);
        return new PageResult<>(rows, total == null ? 0 : total, page, size);
    }

    @Override
    public Optional<ContractRecord> lock(String id) {
        return find("id = :id FOR UPDATE", new MapSqlParameterSource("id", required(id)));
    }

    @Override
    public Optional<ContractRevisionRecord> signedRequest(String id, String key) {
        return queries.sql("""
            SELECT * FROM merchant_contract_revision
            WHERE contract_id = :id AND request_key = :key
            """)
                .param("id", required(id))
                .param("key", required(key))
                .query(ContractRevisionRow.class)
                .optional()
                .map(MerchantContractGatewayImpl::toRevision);
    }

    @Override
    public int nextRevision(String id) {
        return queries.sql("""
            SELECT MAX(revision) + 1 FROM merchant_contract_revision WHERE contract_id = :id
            """).param("id", required(id)).query(Integer.class).single();
    }

    @Override
    public PageResult<ContractRevisionRecord> history(String id, int page, int size) {
        long total = queries.sql("SELECT COUNT(*) FROM merchant_contract_revision WHERE contract_id = :id")
                .param("id", required(id))
                .query(Long.class)
                .single();
        var versions = queries
                .sql("""
                    SELECT * FROM merchant_contract_revision WHERE contract_id = :id
                    ORDER BY revision DESC LIMIT :size OFFSET :offset
                    """)
                .param("id", id)
                .param("size", size)
                .param("offset", (page - 1L) * size)
                .query(ContractRevisionRow.class)
                .list()
                .stream()
                .map(MerchantContractGatewayImpl::toRevision)
                .toList();
        return new PageResult<>(versions, total, page, size);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(ContractRecord header, ContractRevisionRecord revision) {
        var now = LocalDateTime.now(clock);
        if (!header.id().equals(revision.contractId())
                || queries.sql("""
                    UPDATE merchant_contract SET generation = generation + 1, updated_at = :now
                    WHERE id = :id AND generation = :generation AND status = 'NORMAL'
                    """)
                                .param("id", header.id())
                                .param("now", now)
                                .param("generation", header.generation())
                                .update()
                        != 1) {
            throw new CommonException(ContractResultCodeEnum.CONFLICT);
        }
        insertRevision(revision, now);
    }

    @Override
    public Optional<String> activationDigest(String id, String key) {
        return queries.sql("""
            SELECT request_digest FROM merchant_contract_activation WHERE contract_id = :id AND request_key = :key
            """)
                .param("id", required(id))
                .param("key", required(key))
                .query(String.class)
                .optional();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void activate(
            ContractRecord header,
            ContractRevisionRecord revision,
            String receiptId,
            String requestKey,
            String digest,
            String actor) {
        var now = LocalDateTime.now(clock);
        var args = new MapSqlParameterSource("id", header.id())
                .addValue("prior", header.activeRevision())
                .addValue("target", revision.revision())
                .addValue("generation", header.generation())
                .addValue("plan", revision.planVersionId())
                .addValue("now", now)
                .addValue("receipt", receiptId)
                .addValue("key", requestKey)
                .addValue("digest", digest)
                .addValue("actor", actor);
        if (!header.id().equals(revision.contractId()) || jdbc.update("""
            UPDATE merchant_contract SET active_revision = :target, plan_version_id = :plan,
                generation = generation + 1, updated_at = :now
            WHERE id = :id AND generation = :generation AND active_revision = :prior
                AND status = 'NORMAL' AND active_revision < :target
            """, args) != 1 || jdbc.update("""
                    INSERT INTO merchant_contract_activation
                        (id, contract_id, generation, previous_revision, active_revision, request_key,
                         request_digest, activated_by, created_at, updated_at)
                    VALUES (:receipt, :id, :generation + 1, :prior, :target, :key, :digest, :actor, :now, :now)
                    """, args) != 1) {
            throw new CommonException(ContractResultCodeEnum.CONFLICT);
        }
    }
}
