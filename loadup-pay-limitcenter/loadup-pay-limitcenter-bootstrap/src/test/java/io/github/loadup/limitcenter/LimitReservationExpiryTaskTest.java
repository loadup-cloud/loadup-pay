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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.limitcenter.app.service.LimitExecutionService;
import io.github.loadup.limitcenter.domain.gateway.MerchantLimitGateway.ExpiryCandidate;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class LimitReservationExpiryTaskTest {
    @Test
    void keepsCutoffAcrossPagesAndRetriesFailureAfterShortPageWrap() {
        var execution = mock(LimitExecutionService.class);
        var instant = new AtomicReference<>(Instant.parse("2026-12-08T10:00:00Z"));
        var clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(ignored -> instant.get());
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);

        var initialCutoff = LocalDateTime.of(2026, 12, 8, 10, 0);
        var candidates = new ArrayList<ExpiryCandidate>();
        var leases = new HashMap<String, LocalDateTime>();
        var failed = new ExpiryCandidate("000-failed", "000-failed", initialCutoff.minusSeconds(1));
        var skipped = candidateAt("001-skipped", initialCutoff);
        candidates.add(failed);
        candidates.add(skipped);
        for (int i = 2; i < 250; i++) {
            candidates.add(new ExpiryCandidate(
                    String.format("old-%03d", i), String.format("old-%03d", i), initialCutoff.minusSeconds(1)));
        }

        when(execution.claimDueReservations(any(), any(), eq(100))).thenAnswer(invocation -> {
            LocalDateTime cutoff = invocation.getArgument(0);
            ExpiryCandidate after = invocation.getArgument(1);
            LocalDateTime now = LocalDateTime.ofInstant(instant.get(), ZoneOffset.UTC);
            var page = candidates.stream()
                    .filter(value -> !value.expiresAt().isAfter(cutoff))
                    .filter(value -> after == null || ORDER.compare(value, after) > 0)
                    .filter(value ->
                            !leases.getOrDefault(value.id(), LocalDateTime.MIN).isAfter(now))
                    .sorted(ORDER)
                    .limit(100)
                    .toList();
            page.forEach(value -> leases.put(value.id(), now.plusMinutes(1)));
            return page;
        });

        var firstAttempt = new HashSet<String>();
        doAnswer(invocation -> {
                    String operationId = invocation.getArgument(0);
                    if (operationId.equals(failed.operationId()) && firstAttempt.add(operationId)) {
                        throw new IllegalStateException("transient expiry failure");
                    }
                    if (operationId.equals(skipped.operationId()) && firstAttempt.add(operationId)) {
                        return null;
                    }
                    candidates.removeIf(value -> value.operationId().equals(operationId));
                    leases.remove(operationId);
                    return null;
                })
                .when(execution)
                .expireDue(any(), any());

        var task = new LimitReservationExpiryTask(execution, clock);
        task.execute();
        addArrivals(candidates, initialCutoff.plusSeconds(30), 100);
        advanceTick(instant);
        task.execute();
        addArrivals(candidates, initialCutoff.plusSeconds(60), 100);
        advanceTick(instant);
        task.execute();
        addArrivals(candidates, initialCutoff.plusSeconds(90), 100);
        advanceTick(instant);
        task.execute();

        var cutoffCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
        var cursorCaptor = ArgumentCaptor.forClass(ExpiryCandidate.class);
        verify(execution, times(4)).claimDueReservations(cutoffCaptor.capture(), cursorCaptor.capture(), eq(100));
        assertEquals(
                List.of(initialCutoff, initialCutoff, initialCutoff, initialCutoff.plusSeconds(90)),
                cutoffCaptor.getAllValues());
        assertEquals(
                Arrays.asList(null, candidateAt("old-099", initialCutoff), candidateAt("old-199", initialCutoff), null),
                cursorCaptor.getAllValues());
        verify(execution, times(2)).expireDue(eq(failed.operationId()), any());
        verify(execution, times(2)).expireDue(eq(skipped.operationId()), any());
        assertFalse(candidates.contains(skipped), "the skipped reservation is retried and removed after wrap");
        assertFalse(candidates.contains(failed), "the failed reservation is retried and removed after wrap");
    }

    private static final Comparator<ExpiryCandidate> ORDER =
            Comparator.comparing(ExpiryCandidate::expiresAt).thenComparing(ExpiryCandidate::id);

    private static ExpiryCandidate candidateAt(String id, LocalDateTime expiresAt) {
        return new ExpiryCandidate(id, id, expiresAt.minusSeconds(1));
    }

    private static void addArrivals(List<ExpiryCandidate> candidates, LocalDateTime expiresAt, int count) {
        for (int i = 0; i < count; i++) {
            String id = String.format("new-%s-%03d", expiresAt.toString(), i);
            candidates.add(new ExpiryCandidate(id, id, expiresAt));
        }
    }

    private static void advanceTick(AtomicReference<Instant> instant) {
        instant.updateAndGet(value -> value.plusSeconds(30));
    }
}
