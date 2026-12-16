/*
 * Copyright (C) 2026 LoadUp Cloud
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
package io.github.loadup.limitcenter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class LimitReservationInventoryTaskTest {
    @Test
    void samplesActiveReservationCountAndOldestAgeByState() throws Exception {
        DataSource source = mock(DataSource.class);
        var connection = mock(Connection.class);
        var statement = mock(Statement.class);
        var result = mock(ResultSet.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(result);
        when(result.next()).thenReturn(true, false);
        when(result.getString("state")).thenReturn("RESERVED");
        when(result.getLong("active_count")).thenReturn(2L);
        when(result.getLong("oldest_age")).thenReturn(95L);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        @SuppressWarnings("unchecked")
        ObjectProvider<MeterRegistry> providers = mock(ObjectProvider.class);
        when(providers.getIfAvailable()).thenReturn(registry);

        var task = new LimitReservationInventoryTask(source, providers);
        task.execute();

        assertEquals(
                2,
                registry.get("loadup.limitcenter.reservation.active.count")
                        .tags(Tags.of("state", "reserved"))
                        .gauge()
                        .value());
        assertEquals(
                95,
                registry.get("loadup.limitcenter.reservation.active.oldest.age")
                        .tags(Tags.of("state", "reserved"))
                        .gauge()
                        .value());
        assertEquals(
                0,
                registry.get("loadup.limitcenter.reservation.active.count")
                        .tags(Tags.of("state", "executing"))
                        .gauge()
                        .value());
        registry.close();
    }
}
