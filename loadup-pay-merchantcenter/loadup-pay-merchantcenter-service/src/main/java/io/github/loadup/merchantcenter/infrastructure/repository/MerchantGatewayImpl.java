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
package io.github.loadup.merchantcenter.infrastructure.repository;

import io.github.loadup.commons.domain.PageResult;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.merchantcenter.client.error.MerchantResultCodeEnum;
import io.github.loadup.merchantcenter.domain.gateway.MerchantGateway;
import io.github.loadup.merchantcenter.domain.model.Merchant;
import io.github.loadup.merchantcenter.infrastructure.converter.MerchantStorageConverter;
import io.github.loadup.merchantcenter.infrastructure.dataobject.MerchantDO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.namedparam.BeanPropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** JDBC-backed implementation of the merchant gateway. */
@Repository
public class MerchantGatewayImpl implements MerchantGateway {
    private static final String COLUMNS = "id, merchant_code, name, short_name, logo_url, type, industry, country, "
            + "province, city, address, registration_no, contact_name, contact_phone, contact_email, status, "
            + "row_version, created_by, updated_by, created_at, updated_at";
    private final JdbcClient queries;
    private final NamedParameterJdbcTemplate jdbc;
    private final MerchantStorageConverter converter;
    private final Clock clock;
    private final BeanPropertyRowMapper<MerchantDO> rowMapper = BeanPropertyRowMapper.newInstance(MerchantDO.class);

    public MerchantGatewayImpl(NamedParameterJdbcTemplate jdbc, MerchantStorageConverter converter, Clock clock) {
        this.jdbc = jdbc;
        this.queries = JdbcClient.create(jdbc);
        this.converter = converter;
        this.clock = clock;
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) {
            throw new CommonException(MerchantResultCodeEnum.ID_REQUIRED);
        }
        return value;
    }

    @Override
    public Optional<Merchant> find(String id) {
        return queries.sql("SELECT * FROM merchant_profile WHERE id = :id")
                .param("id", required(id))
                .query(MerchantDO.class)
                .optional()
                .map(converter::toMerchant);
    }

    @Override
    public Optional<Merchant> lock(String id) {
        var dataSource = jdbc.getJdbcTemplate().getDataSource();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || dataSource == null
                || !TransactionSynchronizationManager.hasResource(dataSource)) {
            throw new IllegalStateException("Merchant lock requires a writable transaction on its data source");
        }
        return read(id, true);
    }

    private Optional<Merchant> read(String id, boolean lock) {
        var params = new MapSqlParameterSource().addValue("id", required(id));
        return jdbc
                .query(
                        "SELECT " + COLUMNS + " FROM merchant_profile WHERE id = :id" + (lock ? " FOR UPDATE" : ""),
                        params,
                        rowMapper)
                .stream()
                .findFirst()
                .map(converter::toMerchant);
    }

    @Override
    public void insert(Merchant merchant) {
        MerchantDO row = converter.toDO(merchant);
        required(row.getId());
        LocalDateTime now = LocalDateTime.now(clock);
        if (row.getCreatedAt() == null) {
            row.setCreatedAt(now);
        }
        row.setUpdatedAt(now);
        int count = JdbcInsert.ifAbsent(jdbc, "uk_merchant_profile_code", """
            INSERT INTO merchant_profile (id, merchant_code, name, short_name, logo_url, type, industry, country,
                province, city, address, registration_no, contact_name, contact_phone, contact_email, status,
                row_version, created_by, updated_by, created_at, updated_at)
            VALUES (:id, :merchantCode, :name, :shortName, :logoUrl, :type, :industry, :country, :province,
                :city, :address, :registrationNo, :contactName, :contactPhone, :contactEmail, :status,
                :rowVersion, :createdBy, :updatedBy, :createdAt, :updatedAt)
            """, new BeanPropertySqlParameterSource(row));
        if (count == 0) {
            throw new CommonException(MerchantResultCodeEnum.CONFLICT);
        }
        if (count != 1) {
            throw new IllegalStateException("Unexpected merchant insert count");
        }
    }

    @Override
    public void update(Merchant merchant, long expected) {
        if (expected < 1 || expected == Long.MAX_VALUE || merchant.rowVersion() != expected + 1) {
            throw new CommonException(MerchantResultCodeEnum.CONFLICT);
        }
        MerchantDO row = converter.toDO(merchant);
        required(row.getId());
        row.setUpdatedAt(LocalDateTime.now(clock));
        var source = new BeanPropertySqlParameterSource(row);
        var params = new MapSqlParameterSource();
        for (String name : source.getReadablePropertyNames()) {
            params.addValue(name, source.getValue(name));
        }
        params.addValue("expected", expected);
        int changed = jdbc.update("""
            UPDATE merchant_profile SET name = :name, short_name = :shortName, logo_url = :logoUrl,
                type = :type, industry = :industry, country = :country, province = :province, city = :city,
                address = :address, registration_no = :registrationNo, contact_name = :contactName,
                contact_phone = :contactPhone, contact_email = :contactEmail, status = :status,
                row_version = :rowVersion, updated_by = :updatedBy, updated_at = :updatedAt
            WHERE id = :id AND merchant_code = :merchantCode
                AND row_version = :expected
            """, params);
        if (changed != 1) {
            throw new CommonException(MerchantResultCodeEnum.CONFLICT);
        }
    }

    @Override
    public PageResult<Merchant> page(Filter filter, int page, int size) {
        var sql = new StringBuilder(" FROM merchant_profile WHERE TRUE");
        var params = new MapSqlParameterSource();
        match(sql, params, "id", filter.merchantId(), false);
        match(sql, params, "merchant_code", filter.code(), false);
        match(sql, params, "name", filter.name(), true);
        match(sql, params, "short_name", filter.shortName(), true);
        match(sql, params, "type", filter.type(), false);
        match(sql, params, "industry", filter.industry(), false);
        match(sql, params, "country", filter.country(), false);
        match(sql, params, "province", filter.province(), true);
        match(sql, params, "city", filter.city(), true);
        if (filter.status() != null) {
            sql.append(" AND status = :status");
            params.addValue("status", filter.status().name());
        }
        Long count = jdbc.queryForObject("SELECT COUNT(*)" + sql, params, Long.class);
        params.addValue("limit", size).addValue("offset", (long) (page - 1) * size);
        var rows = jdbc.query(
                "SELECT " + COLUMNS + sql + " ORDER BY created_at DESC, id ASC LIMIT :limit OFFSET :offset",
                params,
                rowMapper);
        return new PageResult<>(
                rows.stream().map(converter::toMerchant).toList(), count == null ? 0 : count, page, size);
    }

    // Column names are fixed above. Substring search treats % and _ as ordinary characters.
    private static void match(
            StringBuilder sql, MapSqlParameterSource params, String column, String value, boolean contains) {
        if (value == null || value.isBlank()) return;
        if (contains) {
            sql.append(" AND strpos(lower(")
                    .append(column)
                    .append("), lower(:")
                    .append(column)
                    .append(")) > 0");
        } else {
            sql.append(" AND ").append(column).append(" = :").append(column);
        }
        params.addValue(column, value.strip());
    }
}
