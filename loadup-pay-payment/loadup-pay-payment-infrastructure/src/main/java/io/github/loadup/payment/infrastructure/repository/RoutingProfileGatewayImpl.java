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
import io.github.loadup.payment.app.port.PaymentWriteConflictException;
import io.github.loadup.payment.app.port.RoutingProfileCodec;
import io.github.loadup.payment.domain.gateway.RoutingProfileGateway;
import io.github.loadup.payment.domain.model.RoutingProfile;
import io.github.loadup.payment.infrastructure.converter.RoutingProfileStorageConverter;
import io.github.loadup.payment.infrastructure.dataobject.RoutingProfileDO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** MyBatis-backed implementation of the routing profile gateway. */
@Repository
public class RoutingProfileGatewayImpl implements RoutingProfileGateway {
    private static final String COLUMNS = "id, created_at, updated_at, profile_ref, payee_merchant_id, "
            + "spec_payload, content_hash, caller_service_id, request_key, request_digest, published_at";
    private final NamedParameterJdbcTemplate jdbc;
    private final RoutingProfileStorageConverter converter;
    private final RoutingProfileCodec codec;
    private final Clock clock;

    public RoutingProfileGatewayImpl(
            NamedParameterJdbcTemplate jdbc,
            RoutingProfileStorageConverter converter,
            RoutingProfileCodec codec,
            Clock clock) {
        this.jdbc = jdbc;
        this.converter = converter;
        this.codec = codec;
        this.clock = clock;
    }

    @Override
    public Optional<RoutingProfile> find(String ref) {
        var args = new MapSqlParameterSource().addValue("ref", ref);
        var row = jdbc
                .query(
                        "SELECT " + COLUMNS + " FROM payment_routing_profile WHERE " + "profile_ref = :ref",
                        args,
                        BeanPropertyRowMapper.newInstance(RoutingProfileDO.class))
                .stream()
                .findFirst()
                .orElse(null);
        return decode(row);
    }

    @Override
    public Optional<RoutingProfile> findRequest(String caller, String key) {
        var args = new MapSqlParameterSource().addValue("caller", caller).addValue("key", key);
        var row = jdbc
                .query(
                        "SELECT "
                                + COLUMNS
                                + " FROM payment_routing_profile WHERE "
                                + "caller_service_id = :caller AND request_key = :key",
                        args,
                        BeanPropertyRowMapper.newInstance(RoutingProfileDO.class))
                .stream()
                .findFirst()
                .orElse(null);
        return decode(row);
    }

    private Optional<RoutingProfile> decode(RoutingProfileDO row) {
        if (row == null) {
            return Optional.empty();
        }
        try {
            var spec = codec.decode(row.getSpecPayload(), row.getContentHash());
            if (!spec.profileRef().equals(row.getProfileRef())
                    || !spec.payeeMerchantId().equals(row.getPayeeMerchantId())
                    || !codec.requestDigest(row.getCallerServiceId(), row.getRequestKey(), row.getContentHash())
                            .equals(row.getRequestDigest())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return Optional.of(converter.toDomain(row, spec));
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public void insert(RoutingProfile profile) {
        TransactionGuard.requireWritable(jdbc, INVALID_STATE);
        String payload = codec.encode(profile.spec());
        if (!codec.checksum(payload).equals(profile.contentHash())
                || !codec.requestDigest(profile.callerServiceId(), profile.requestKey(), profile.contentHash())
                        .equals(profile.requestDigest())) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var row = converter.toDO(profile, payload);
        var now = LocalDateTime.now(clock);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        int inserted = JdbcInsert.ifAbsent(
                jdbc, "uk_payment_routing_profile_request", """
                    INSERT INTO payment_routing_profile (id, created_at, updated_at, profile_ref,
                        payee_merchant_id, spec_payload, content_hash, caller_service_id, request_key, request_digest, published_at)
                    VALUES (:id, :createdAt, :updatedAt, :profileRef, :payeeMerchantId, :specPayload,
                        :contentHash, :callerServiceId, :requestKey, :requestDigest, :publishedAt)
                    """, new BeanPropertySqlParameterSource(row));
        if (inserted == 0) {
            throw new PaymentWriteConflictException("Routing profile request key already exists");
        }
        if (inserted != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    @Override
    public List<String> references(String merchant, String after) {
        return jdbc.queryForList(
                """
                SELECT profile_ref FROM payment_routing_profile
                WHERE payee_merchant_id = :merchant AND profile_ref > :after
                ORDER BY profile_ref LIMIT 50
                """, new MapSqlParameterSource("merchant", merchant).addValue("after", after), String.class);
    }
}
