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

import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.INVALID_STATE;
import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.NOT_FOUND;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Assignment;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Entry;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Save;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Scope;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Settings;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Store;
import io.github.loadup.merchantcenter.contract.app.port.CollectionGateway;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcCollectionGateway implements CollectionGateway {
    private final JdbcTemplate db;
    private final Clock clock;
    private final IdGenerator ids;
    private final String staticProduct;
    private final SecureRandom random = new SecureRandom();

    public JdbcCollectionGateway(
            NamedParameterJdbcTemplate jdbc,
            Clock clock,
            IdGenerator ids,
            @Value("${STATIC_QR_PRODUCT_ID:}") String staticProduct) {
        this.db = jdbc.getJdbcTemplate();
        this.clock = clock;
        this.ids = ids;
        this.staticProduct = staticProduct;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Store> stores(String merchantId) {
        return db.query(
                """
                SELECT id,store_code,store_name,active,row_version FROM merchant_store
                WHERE merchant_id=? ORDER BY store_code
                """,
                (rs, i) -> new Store(
                        merchantId, rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getLong(5)),
                merchantId);
    }

    @Override
    @Transactional(readOnly = true)
    public Settings settings(Scope scope) {
        var stores = stores(scope.merchantId());
        var entries = db.query(
                """
                SELECT id,scope_type,scope_id,mode,profile_ref,row_version FROM merchant_collection_assignment
                WHERE merchant_id=? AND product_id=? ORDER BY scope_type,scope_id
                """,
                (rs, i) -> new Entry(
                        rs.getString(1),
                        new Assignment(
                                scope,
                                "STORE".equals(rs.getString(2)) ? rs.getString(3) : null,
                                rs.getString(4),
                                rs.getString(5),
                                rs.getLong(6)),
                        staticProduct.equals(scope.productId())),
                scope.merchantId(),
                scope.productId());
        return new Settings(stores, entries);
    }

    @Override
    @Transactional
    public Store save(Store s) {
        var now = LocalDateTime.now(clock);
        String id = s.storeId();
        int changed;
        if (id == null) {
            if (s.rowVersion() != 0) throw new CommonException(INVALID_ARGUMENT);
            id = ids.generate();
            changed = db.update("""
                    INSERT INTO merchant_store(id,merchant_id,store_code,store_name,active,row_version,created_at,updated_at)
                    SELECT ?,id,?,?,?,1,?,? FROM merchant_profile WHERE id=?
                    ON CONFLICT (merchant_id,store_code) DO NOTHING
                    """, id, s.storeCode(), s.storeName(), s.active(), now, now, s.merchantId());
        } else {
            changed = db.update("""
                    UPDATE merchant_store SET store_name=?,active=?,updated_at=?,row_version=row_version+1
                    WHERE merchant_id=? AND id=? AND store_code=? AND row_version=?
                    """, s.storeName(), s.active(), now, s.merchantId(), id, s.storeCode(), s.rowVersion());
        }
        if (changed != 1) throw new CommonException(INVALID_STATE);
        return new Store(s.merchantId(), id, s.storeCode(), s.storeName(), s.active(), s.rowVersion() + 1);
    }

    @Override
    @Transactional
    public Entry assign(Save save) {
        var a = save.assignment();
        var scope = a.scope();
        boolean routed = "PROFILE".equals(a.mode());
        if (routed != (a.profileRef() != null) || routed == save.capabilities().isEmpty()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        String merchant = scope.merchantId();
        String product = scope.productId();
        // Same lock order as first admission, including creation of a previously absent override.
        if (db.queryForList(
                                "SELECT id FROM merchant_contract WHERE merchant_id=? AND product_id=? FOR UPDATE",
                                String.class,
                                merchant,
                                product)
                        .size()
                != 1) throw new CommonException(NOT_FOUND);
        if (a.storeId() != null && !active(merchant, a.storeId())) throw new CommonException(INVALID_STATE);
        String type = a.storeId() == null ? "MERCHANT" : "STORE";
        String key = a.storeId() == null ? merchant : a.storeId();
        var now = LocalDateTime.now(clock);
        String capabilities = String.join(",", save.capabilities());
        List<String> idsChanged;
        if (a.rowVersion() == 0) {
            byte[] token = new byte[24];
            random.nextBytes(token);
            idsChanged = db.queryForList(
                    """
                    INSERT INTO merchant_collection_assignment(id,merchant_id,product_id,scope_type,scope_id,
                        mode,profile_ref,capabilities,code_id,row_version,created_at,updated_at)
                    VALUES (?,?,?,?,?,?,?,?,?,1,?,?) ON CONFLICT (merchant_id,product_id,scope_type,scope_id)
                    DO NOTHING RETURNING id
                    """,
                    String.class,
                    ids.generate(),
                    merchant,
                    product,
                    type,
                    key,
                    a.mode(),
                    a.profileRef(),
                    capabilities,
                    HexFormat.of().formatHex(token),
                    now,
                    now);
        } else {
            idsChanged = db.queryForList(
                    """
                    UPDATE merchant_collection_assignment SET mode=?,profile_ref=?,capabilities=?,
                        row_version=row_version+1,updated_at=?
                    WHERE merchant_id=? AND product_id=? AND scope_type=? AND scope_id=? AND row_version=?
                    RETURNING id
                    """,
                    String.class,
                    a.mode(),
                    a.profileRef(),
                    capabilities,
                    now,
                    merchant,
                    product,
                    type,
                    key,
                    a.rowVersion());
        }
        if (idsChanged.size() != 1) throw new CommonException(INVALID_STATE);
        return new Entry(
                idsChanged.getFirst(),
                new Assignment(scope, a.storeId(), a.mode(), a.profileRef(), a.rowVersion() + 1),
                staticProduct.equals(product));
    }

    private boolean active(String merchant, String store) {
        return db.queryForList(
                        "SELECT active FROM merchant_store WHERE merchant_id=? AND id=? FOR SHARE",
                        Boolean.class,
                        merchant,
                        store)
                .equals(List.of(true));
    }

    @Override
    public String code(String id) {
        var codes = db.queryForList("""
                SELECT code_id FROM merchant_collection_assignment WHERE id=? AND product_id=? AND mode<>'DISABLED'
                """, String.class, id, staticProduct);
        if (codes.size() != 1) throw new CommonException(NOT_FOUND);
        return codes.getFirst();
    }

    @Override
    public Target target(String code, String product) {
        if (!staticProduct.equals(product)) throw new CommonException(NOT_FOUND);
        var rows =
                db.query("""
                SELECT a.merchant_id,s.id,s.store_name FROM merchant_collection_assignment a
                LEFT JOIN merchant_store s ON a.scope_type='STORE' AND s.id=a.scope_id AND s.merchant_id=a.merchant_id
                WHERE a.code_id=? AND a.product_id=? AND (a.scope_type='MERCHANT' OR s.id IS NOT NULL)
                """, (rs, i) -> new Target(rs.getString(1), rs.getString(2), rs.getString(3)), code, product);
        if (rows.size() != 1) throw new CommonException(NOT_FOUND);
        return rows.getFirst();
    }

    @Override
    public Route resolve(String merchant, String product, String store) {
        var rows = db.query(
                """
                SELECT a.profile_ref, a.capabilities, a.mode, s.store_code, s.store_name, m.merchant_code, m.name
                FROM merchant_profile m
                LEFT JOIN merchant_store s ON s.merchant_id=m.id AND s.id=? AND s.active
                LEFT JOIN merchant_collection_assignment a ON a.merchant_id=m.id AND a.product_id=?
                    AND a.mode<>'INHERIT'
                    AND (a.scope_type='MERCHANT' OR (a.scope_type='STORE' AND a.scope_id=s.id))
                WHERE m.id=? AND (CAST(? AS varchar) IS NULL OR s.id IS NOT NULL)
                ORDER BY CASE WHEN a.scope_type='STORE' THEN 0 ELSE 1 END LIMIT 1
                """,
                (rs, i) -> new Route(
                        rs.getString(1),
                        rs.getString(2) == null
                                ? List.of()
                                : List.of(rs.getString(2).split(",")),
                        "DISABLED".equals(rs.getString(3)),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getString(7)),
                store,
                product,
                merchant,
                store);
        return rows.isEmpty() ? new Route(null, List.of(), true, null, null, null, null) : rows.getFirst();
    }
}
