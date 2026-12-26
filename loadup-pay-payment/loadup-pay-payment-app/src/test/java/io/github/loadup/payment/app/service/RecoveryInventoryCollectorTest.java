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
package io.github.loadup.payment.app.service;

import static io.github.loadup.payment.app.model.RecoveryInventoryCell.Kind.PAYMENT;
import static io.github.loadup.payment.app.model.RecoveryInventoryCell.Kind.PAYMENT_CLOSING;
import static io.github.loadup.payment.app.model.RecoveryInventoryCell.Kind.REFUND;
import static io.github.loadup.payment.app.model.RecoveryTaskFailureCell.Kind.COLLECTION;
import static io.github.loadup.payment.app.model.RecoveryTaskFailureCell.Kind.DELIVERY;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.payment.app.model.RecoveryInventoryCell;
import io.github.loadup.payment.app.model.RecoveryTaskFailureCell;
import io.github.loadup.payment.app.port.RecoveryInventoryReader;
import io.github.loadup.payment.domain.policy.RecoveryEscalationPolicy;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class RecoveryInventoryCollectorTest {
    private static final LocalDateTime AT = LocalDateTime.of(2026, 10, 27, 12, 0);

    private static List<RecoveryTaskFailureCell> emptyFailures() {
        return List.of(
                RecoveryTaskFailureCell.empty(COLLECTION),
                RecoveryTaskFailureCell.empty(RecoveryTaskFailureCell.Kind.REFUND),
                RecoveryTaskFailureCell.empty(RecoveryTaskFailureCell.Kind.INTEGRITY),
                RecoveryTaskFailureCell.empty(DELIVERY));
    }

    private static RecoveryInventoryCollector collector(
            RecoveryInventoryReader reader, MeterRegistry registry, Clock clock, boolean enabled) {
        var transactions = new PaymentAcceptanceTransactions(new PaymentAcceptanceServiceTest.UnitTransactions());
        return new RecoveryInventoryCollector(
                reader,
                transactions,
                clock,
                new StaticListableBeanFactory(Map.of("registry", registry)).getBeanProvider(MeterRegistry.class),
                new RecoveryEscalationPolicy(900L, 86400L),
                enabled,
                300);
    }

    private static double gauge(MeterRegistry registry, String suffix, String kind) {
        var search = registry.get(RecoveryInventoryCollector.PREFIX + suffix);
        if (kind != null) {
            search.tag("kind", kind);
        }
        return search.gauge().value();
    }

    @Test
    void completeScopePublishesOneSnapshotAndScrapesDoNotQueryTheDatabase() {
        var reader = mock(RecoveryInventoryReader.class);
        var clock = new MutableClock();
        when(reader.readTaskFailures())
                .thenReturn(List.of(
                        new RecoveryTaskFailureCell(COLLECTION, 2L, AT.minusMinutes(45)),
                        RecoveryTaskFailureCell.empty(RecoveryTaskFailureCell.Kind.REFUND),
                        RecoveryTaskFailureCell.empty(RecoveryTaskFailureCell.Kind.INTEGRITY),
                        new RecoveryTaskFailureCell(DELIVERY, 1L, AT.minusMinutes(5))));
        when(reader.read()).thenAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return List.of(
                    new RecoveryInventoryCell(PAYMENT, 2L, 10000L, AT.minusHours(2)),
                    new RecoveryInventoryCell(REFUND, 1L, 700L, AT.minusMinutes(10)),
                    new RecoveryInventoryCell(PAYMENT_CLOSING, 1L, 500L, AT.minusHours(3)));
        });
        try {
            var registry = new SimpleMeterRegistry();
            var collector = collector(reader, registry, clock, true);
            assertTrue(Double.isNaN(gauge(registry, ".unknown.count", "payment")));
            assertEquals(0.0, gauge(registry, ".initialized", null));
            assertEquals(900.0, gauge(registry, ".unknown.review.after", null));
            assertEquals(86400.0, gauge(registry, ".unknown.urgent.after", null));
            assertEquals(300.0, gauge(registry, ".sample.interval", null));
            collector.execute();
            assertEquals(2.0, gauge(registry, ".unknown.count", "payment"));
            assertEquals(10000.0, gauge(registry, ".unknown.nominal.amount", "payment"));
            assertEquals(7200.0, gauge(registry, ".unknown.oldest.age", "payment"));
            assertEquals(1.0, gauge(registry, ".unknown.count", "refund"));
            assertEquals(10800.0, gauge(registry, ".unknown.oldest.age", "payment_closing"));
            assertEquals(700.0, gauge(registry, ".unknown.nominal.amount", "refund"));
            assertEquals(2.0, gauge(registry, ".failed.count", "collection"));
            assertEquals(2700.0, gauge(registry, ".failed.oldest.age", "collection"));
            assertEquals(1.0, gauge(registry, ".failed.count", "delivery"));
            assertEquals(300.0, gauge(registry, ".failed.oldest.age", "delivery"));
            assertEquals(0.0, gauge(registry, ".failed.count", "refund"));
            assertEquals(0.0, gauge(registry, ".failed.oldest.age", "refund"));
            assertEquals(1.0, gauge(registry, ".initialized", null));
            verify(reader, times(1)).read();
            verify(reader, times(1)).readTaskFailures();
            collector.execute();
            for (int i = 0; i < 5; i++) {
                gauge(registry, ".unknown.count", "payment");
            }
            verifyNoMoreInteractions(reader);
        } catch (Exception e) {
            throw new AssertionError("Unexpected failure while checking recovery inventory collection", e);
        }
    }

    @Test
    void oneFailedReadRetainsTheWholeOldSnapshotAndExposesItsAge() {
        var reader = mock(RecoveryInventoryReader.class);
        var clock = new MutableClock();
        var fail = new AtomicBoolean();
        var reads = new AtomicInteger();
        var original = new CommonException(DEPENDENCY_UNAVAILABLE);
        when(reader.readTaskFailures()).thenReturn(emptyFailures());
        when(reader.read()).thenAnswer(call -> {
            if (fail.get() && reads.incrementAndGet() >= 1) {
                throw original;
            }
            long count = fail.get() ? 99L : 1L;
            return List.of(
                    new RecoveryInventoryCell(PAYMENT, count, count * 100L, AT.minusHours(1)),
                    RecoveryInventoryCell.empty(REFUND),
                    RecoveryInventoryCell.empty(PAYMENT_CLOSING));
        });
        try {
            var registry = new SimpleMeterRegistry();
            var collector = collector(reader, registry, clock, true);
            collector.execute();
            assertEquals(1.0, gauge(registry, ".unknown.count", "payment"));
            clock.advance(Duration.ofSeconds(301));
            when(reader.readTaskFailures())
                    .thenReturn(List.of(
                            new RecoveryTaskFailureCell(COLLECTION, 1L, AT),
                            RecoveryTaskFailureCell.empty(RecoveryTaskFailureCell.Kind.REFUND),
                            RecoveryTaskFailureCell.empty(RecoveryTaskFailureCell.Kind.INTEGRITY),
                            RecoveryTaskFailureCell.empty(DELIVERY)));
            fail.set(true);
            assertSame(original, assertThrows(CommonException.class, collector::execute));
            assertEquals(1.0, gauge(registry, ".unknown.count", "payment"));
            assertEquals(100.0, gauge(registry, ".unknown.nominal.amount", "payment"));
            assertEquals(0.0, gauge(registry, ".failed.count", "collection"));
            assertEquals(301.0, gauge(registry, ".sample.age", null));
            assertEquals(
                    1.0,
                    registry.get(RecoveryInventoryCollector.PREFIX + ".refresh")
                            .tag("outcome", "failure")
                            .counter()
                            .count());
            assertEquals(
                    1.0,
                    registry.get(RecoveryInventoryCollector.PREFIX + ".refresh")
                            .tag("outcome", "success")
                            .counter()
                            .count());
        } catch (Exception e) {
            throw new AssertionError("Unexpected failure while checking recovery inventory collection", e);
        }
    }

    @Test
    void incompleteReaderOutputCannotMasqueradeAsAZeroInventory() {
        var reader = mock(RecoveryInventoryReader.class);
        when(reader.readTaskFailures()).thenReturn(emptyFailures());
        when(reader.read()).thenReturn(List.of(RecoveryInventoryCell.empty(PAYMENT)));
        try {
            var registry = new SimpleMeterRegistry();
            var collector = collector(reader, registry, new MutableClock(), true);
            assertThrows(CommonException.class, collector::execute);
            assertTrue(Double.isNaN(gauge(registry, ".unknown.count", "refund")));
            assertEquals(0.0, gauge(registry, ".initialized", null));
        } catch (Exception e) {
            throw new AssertionError("Unexpected failure while checking recovery inventory collection", e);
        }
    }

    @Test
    void anObservedEmptyScopePublishesZerosAndClockRegressionDoesNotFreezeSampling() {
        var reader = mock(RecoveryInventoryReader.class);
        when(reader.readTaskFailures()).thenReturn(emptyFailures());
        when(reader.read())
                .thenReturn(List.of(
                        RecoveryInventoryCell.empty(PAYMENT),
                        RecoveryInventoryCell.empty(REFUND),
                        RecoveryInventoryCell.empty(PAYMENT_CLOSING)));
        var clock = new MutableClock();
        try {
            var registry = new SimpleMeterRegistry();
            var collector = collector(reader, registry, clock, true);
            collector.execute();
            assertEquals(0.0, gauge(registry, ".unknown.count", "payment"));
            assertEquals(0.0, gauge(registry, ".unknown.oldest.age", "refund"));
            clock.advance(Duration.ofSeconds(-60));
            collector.execute();
            verify(reader, times(2)).read();
            assertEquals(0.0, gauge(registry, ".sample.age", null));
        } catch (Exception e) {
            throw new AssertionError("Unexpected failure while checking recovery inventory collection", e);
        }
    }

    @Test
    void disabledOrUnobservedCollectorsDoNotReadFinancialTables() {
        var reader = mock(RecoveryInventoryReader.class);
        try {
            var registry = new SimpleMeterRegistry();
            collector(reader, registry, new MutableClock(), false).execute();
        } catch (Exception e) {
            throw new AssertionError("Unexpected failure while checking recovery inventory collection", e);
        }
        var transactions = new PaymentAcceptanceTransactions(new PaymentAcceptanceServiceTest.UnitTransactions());
        new RecoveryInventoryCollector(
                        reader,
                        transactions,
                        new MutableClock(),
                        new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class),
                        new RecoveryEscalationPolicy(900L, 86400L),
                        true,
                        300)
                .execute();
        verifyNoInteractions(reader);
        try {
            var registry = new SimpleMeterRegistry();
            assertTrue(true);
        } catch (Exception e) {
            throw new AssertionError("Unexpected failure while checking recovery inventory collection", e);
        }
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> time =
                new AtomicReference<>(AT.atZone(ZoneId.systemDefault()).toInstant());

        void advance(Duration duration) {
            time.updateAndGet(value -> value.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.systemDefault();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(time.get(), zone);
        }

        @Override
        public Instant instant() {
            return time.get();
        }
    }
}
