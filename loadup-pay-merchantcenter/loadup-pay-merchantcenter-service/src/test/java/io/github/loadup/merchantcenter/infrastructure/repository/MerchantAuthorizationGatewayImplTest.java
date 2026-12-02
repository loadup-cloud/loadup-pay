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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.merchantcenter.client.enums.MerchantAction;
import io.github.loadup.merchantcenter.client.enums.PrincipalType;
import io.github.loadup.merchantcenter.domain.model.MerchantActionGrant;
import io.github.loadup.merchantcenter.domain.model.MerchantRelationship;
import io.github.loadup.merchantcenter.infrastructure.dataobject.MerchantActionGrantDO;
import io.github.loadup.merchantcenter.infrastructure.dataobject.MerchantRelationshipDO;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class MerchantAuthorizationGatewayImplTest {

    private static MerchantRelationshipDO relationship(LocalDateTime from) {
        var row = new MerchantRelationshipDO();
        row.setId("relationship");
        row.setParentMerchantId("parent");
        row.setChildMerchantId("child");
        row.setRelationType("MANAGEMENT");
        row.setState("ACTIVE");
        row.setValidFrom(from);
        row.setRowVersion(1);
        return row;
    }

    private static MerchantActionGrantDO grant(LocalDateTime from) {
        var row = new MerchantActionGrantDO();
        row.setId("grant");
        row.setPrincipalType("MERCHANT");
        row.setPrincipalId("parent");
        row.setPayeeMerchantId("child");
        row.setRelationshipId("relationship");
        row.setAction("CREATE_ORDER");
        row.setState("ACTIVE");
        row.setValidFrom(from);
        row.setRowVersion(1);
        return row;
    }

    @Test
    void mapsRelationshipAndGrantRowsToDomainModels() {
        var queries = mock(JdbcClient.class, Answers.RETURNS_DEEP_STUBS);
        var gateway = new MerchantAuthorizationGatewayImpl(mock(JdbcTemplate.class), queries, Clock.systemUTC());
        var from = LocalDateTime.of(2026, 1, 1, 0, 0);
        when(queries.sql(contains("merchant_relationship"))
                        .param("id", "relationship")
                        .query(MerchantRelationshipDO.class)
                        .optional())
                .thenReturn(Optional.of(relationship(from)));
        when(queries.sql(contains("merchant_action_grant"))
                        .param("principal_type", "MERCHANT")
                        .param("principal_id", "parent")
                        .param("payee_merchant_id", "child")
                        .param("action", "CREATE_ORDER")
                        .param("state", List.of("INIT", "ACTIVE"))
                        .query(MerchantActionGrantDO.class)
                        .optional())
                .thenReturn(Optional.of(grant(from)));
        assertEquals(
                MerchantRelationship.init("relationship", "parent", "child", from, null)
                        .activate(),
                gateway.findRelationship("relationship").orElseThrow());
        assertEquals(
                MerchantActionGrant.init(
                                "grant",
                                PrincipalType.MERCHANT,
                                "parent",
                                "child",
                                "relationship",
                                MerchantAction.CREATE_ORDER,
                                from,
                                null)
                        .activate(),
                gateway.findGrant(PrincipalType.MERCHANT, "parent", "child", MerchantAction.CREATE_ORDER)
                        .orElseThrow());
    }

    @Test
    void rejectsLockWithoutTransactionBeforeExecutingSql() {
        var jdbc = mock(JdbcTemplate.class);
        var gateway = new MerchantAuthorizationGatewayImpl(jdbc, mock(JdbcClient.class), Clock.systemUTC());
        assertThrows(CommonException.class, () -> gateway.lockRelationship("relationship"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void acceptsNewActivatedRelationshipAndGrant() throws SQLException {
        var source = mock(DataSource.class);
        var connection = mock(Connection.class);
        when(connection.setSavepoint()).thenReturn(mock(Savepoint.class));
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.getDataSource()).thenReturn(source);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbc.execute(ArgumentMatchers.<ConnectionCallback<Integer>>any()))
                .thenAnswer(
                        call -> call.<ConnectionCallback<Integer>>getArgument(0).doInConnection(connection));
        var gateway = new MerchantAuthorizationGatewayImpl(jdbc, mock(JdbcClient.class), Clock.systemUTC());
        var from = LocalDateTime.of(2026, 1, 1, 0, 0);
        var relationship = MerchantRelationship.init("relationship", "parent", "child", from, null)
                .activate();
        var grant = MerchantActionGrant.init(
                        "grant",
                        PrincipalType.MERCHANT,
                        "parent",
                        "child",
                        "relationship",
                        MerchantAction.CREATE_ORDER,
                        from,
                        null)
                .activate();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.bindResource(source, new Object());
        try {
            gateway.saveRelationship(relationship, -1);
            gateway.saveGrant(grant, -1);
            gateway.saveRelationship(relationship.revoke(), relationship.version());
            gateway.saveGrant(grant.revoke(), grant.version());
            assertThrows(CommonException.class, () -> gateway.saveGrant(grant.revoke(), 0));
            verify(jdbc, times(2)).update(contains("INSERT INTO"), any(Object[].class));
            verify(jdbc, times(2)).update(contains("UPDATE "), any(Object[].class));
        } finally {
            TransactionSynchronizationManager.unbindResource(source);
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
}
