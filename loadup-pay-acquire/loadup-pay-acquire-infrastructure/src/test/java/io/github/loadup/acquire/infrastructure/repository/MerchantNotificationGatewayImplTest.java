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
package io.github.loadup.acquire.infrastructure.repository;

import static io.github.loadup.acquire.client.enums.MerchantNotificationState.ACKED;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.domain.model.MerchantNotificationFilter;
import io.github.loadup.acquire.domain.model.MerchantNotificationSummary;
import io.github.loadup.acquire.infrastructure.converter.MerchantNotificationStorageConverter;
import io.github.loadup.commons.error.CommonException;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class MerchantNotificationGatewayImplTest {
    @Test
    void pageReadsOnlyMetadataAndRejectsInconsistentAcknowledgements() throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var converter = mock(MerchantNotificationStorageConverter.class);
        var gateway = new MerchantNotificationGatewayImpl(converter, jdbc, Clock.systemUTC());
        var at = LocalDateTime.of(2026, 12, 23, 10, 30);
        var filter = new MerchantNotificationFilter("merchant", "order", "event", ACKED, at, at.plusDays(1), 2, 10);
        var row = mock(ResultSet.class);
        when(row.getString("id")).thenReturn("delivery");
        when(row.getString("event_id")).thenReturn("event");
        when(row.getString("order_id")).thenReturn("order");
        when(row.getString("payee_merchant_id")).thenReturn("merchant");
        when(row.getString("event_type")).thenReturn("PaymentSucceeded");
        when(row.getString("aggregate_id")).thenReturn("payment");
        when(row.getLong("source_version")).thenReturn(7L);
        when(row.getString("state")).thenReturn("ACKED");
        when(row.getInt("attempt_count")).thenReturn(2);
        when(row.getInt("retry_max_attempts")).thenReturn(5);
        when(row.getObject("occurred_at", LocalDateTime.class)).thenReturn(at);
        when(row.getObject("expires_at", LocalDateTime.class)).thenReturn(at.plusHours(1));
        when(row.getObject("next_attempt_at", LocalDateTime.class)).thenReturn(at.plusMinutes(2));
        when(row.getObject("acknowledged_at", LocalDateTime.class)).thenReturn(at.plusMinutes(1));
        when(row.getLong("row_version")).thenReturn(9L);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class)))
                .thenReturn(11L);
        when(jdbc.query(
                        anyString(),
                        any(SqlParameterSource.class),
                        ArgumentMatchers.<RowMapper<MerchantNotificationSummary>>any()))
                .thenAnswer(call -> {
                    String sql = call.getArgument(0);
                    assertEquals(
                            "SELECT id, event_id, order_id, payee_merchant_id, event_type, aggregate_id,"
                                    + " source_version, state, attempt_count, retry_max_attempts, occurred_at, expires_at,"
                                    + " next_attempt_at, acknowledged_at, row_version",
                            sql.substring(0, sql.indexOf(" FROM ")));
                    assertTrue(sql.contains("WHERE payee_merchant_id = :payee"));
                    assertTrue(sql.endsWith("ORDER BY occurred_at DESC, id DESC LIMIT :limit OFFSET :offset"));
                    SqlParameterSource args = call.getArgument(1);
                    assertEquals("merchant", args.getValue("payee"));
                    assertEquals(10L, args.getValue("offset"));
                    RowMapper<MerchantNotificationSummary> mapper = call.getArgument(2);
                    return List.of(mapper.mapRow(row, 0));
                });

        var page = gateway.page(filter);
        assertEquals(11L, page.total());
        assertEquals(
                new MerchantNotificationSummary(
                        "delivery",
                        "event",
                        "order",
                        "merchant",
                        "PaymentSucceeded",
                        "payment",
                        7,
                        ACKED,
                        2,
                        5,
                        at,
                        at.plusHours(1),
                        at.plusMinutes(2),
                        at.plusMinutes(1),
                        9),
                page.records().getFirst());
        when(row.getObject("acknowledged_at", LocalDateTime.class)).thenReturn(null);
        assertEquals(
                SNAPSHOT_INVALID,
                assertThrows(CommonException.class, () -> gateway.page(filter)).getResultCode());
        verifyNoInteractions(converter);
    }
}
