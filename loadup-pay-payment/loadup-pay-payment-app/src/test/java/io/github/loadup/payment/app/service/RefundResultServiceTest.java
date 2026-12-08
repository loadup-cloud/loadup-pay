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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.domain.model.RefundReceiptDisposition.APPLIED;
import static io.github.loadup.payment.domain.model.RefundReceiptDisposition.CONFLICT;
import static io.github.loadup.payment.domain.model.RefundReceiptDisposition.IGNORED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.payment.app.converter.RefundExecutionConverter;
import io.github.loadup.payment.app.port.RefundResultCodec;
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.RefundAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.RefundResultGateway;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.RefundChannelReceipt;
import io.github.loadup.payment.domain.model.RefundResultAnomaly;
import io.github.loadup.payment.domain.model.RefundTransactionClaim;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.RefundObservation;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class RefundResultServiceTest {
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(RefundExecutionConverter.class.getPackageName());
    final RefundExecutionConverter converter = context.getBean(RefundExecutionConverter.class);
    final RefundResultGateway results = mock(RefundResultGateway.class);
    final RefundExecutionEvents projections = mock(RefundExecutionEvents.class);
    final ChannelRefundExecutionGateway locks = mock(ChannelRefundExecutionGateway.class);
    final RefundResultCodec codec = mock(RefundResultCodec.class);
    final PaymentAcceptanceServiceTest.UnitTransactions manager = new PaymentAcceptanceServiceTest.UnitTransactions();
    final AtomicReference<ChannelRefundExecution> facts = new AtomicReference<>();
    final AtomicReference<RefundTransactionClaim> claim = new AtomicReference<>();
    final Map<String, RefundChannelReceipt> receipts = new HashMap<>();
    final List<RefundResultAnomaly> anomalies = new ArrayList<>();
    final AtomicInteger ids = new AtomicInteger();
    final RefundAcceptanceGateway acceptances = mock(RefundAcceptanceGateway.class);
    final RefundResultService service = new RefundResultService(
            results,
            locks,
            new PaymentAcceptanceTransactions(manager),
            codec,
            converter,
            () -> "receipt-" + ids.incrementAndGet(),
            Clock.fixed(RefundResultFixtures.NOW.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone()),
            projections,
            acceptances);

    @BeforeEach
    void setup() {
        var original = RefundResultFixtures.initial();
        facts.set(RefundResultFixtures.update(
                original, original.refund().beginSubmission(), RefundResultFixtures.NOW, null, null));
        when(locks.lock("refund")).thenAnswer(c -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return facts.get();
        });
        when(codec.encode(any())).thenReturn("{}");
        when(codec.factsDigest(any())).thenAnswer(c -> {
            RefundObservation o = c.getArgument(0);
            return "%064x"
                    .formatted(Integer.toUnsignedLong(Objects.hash(
                            o.refundId(),
                            o.original(),
                            o.channelRefundNo(),
                            o.originalChannelTransactionNo(),
                            o.kind(),
                            o.amount(),
                            o.channelRefundTransactionNo(),
                            o.succeededAt(),
                            o.acceptedAt())));
        });
        when(results.receipt(eq("refund"), any(), anyString()))
                .thenAnswer(c -> Optional.ofNullable(receipts.get(c.getArgument(1) + "/" + c.getArgument(2))));
        when(results.claim("refund"))
                .thenAnswer(c -> Optional.ofNullable(claim.get())
                        .filter(v -> v.refundId().equals("refund")));
        when(results.transaction(any(), anyString(), anyString()))
                .thenAnswer(c -> Optional.ofNullable(claim.get())
                        .filter(v -> v.channelRefundTransactionNo().equals(c.getArgument(2))));
        doAnswer(c -> {
                    claim.set(c.getArgument(0));
                    return null;
                })
                .when(results)
                .insertClaim(any());
        doAnswer(c -> {
                    facts.set(RefundResultFixtures.update(
                            c.getArgument(0), c.getArgument(1), c.getArgument(2), c.getArgument(3), c.getArgument(4)));
                    return null;
                })
                .when(locks)
                .update(any(), any(), any(), any(), any());
        doAnswer(c -> {
                    RefundChannelReceipt r = c.getArgument(0);
                    receipts.put(r.source() + "/" + r.receiptKey(), r);
                    return null;
                })
                .when(results)
                .insertReceipt(any());
        doAnswer(c -> {
                    anomalies.add(c.getArgument(0));
                    return null;
                })
                .when(results)
                .recordAnomaly(any());
    }

    @AfterEach
    void close() {
        context.close();
    }

    RefundObservation observation(ChannelRefundOutcome.Kind kind, String key) {
        return RefundResultFixtures.observation(kind, key, RefundObservation.Source.CALLBACK);
    }

    @Test
    void successAtomicallyConsumesTheHoldAndAdvancesOnlyTheFrozenChildAndRequest() {
        var result = service.record(observation(ChannelRefundOutcome.Kind.SUCCEEDED, "event"));
        assertEquals(APPLIED, result.disposition());
        assertEquals(RefundState.SUCCEEDED, facts.get().refund().state());
        assertEquals(1, manager.commits);
        assertEquals(result.receiptId(), claim.get().receiptId());
        assertEquals("original-transaction", claim.get().originalChannelTransactionNo());
        assertEquals(RefundResultFixtures.NOW, facts.get().succeededAt());
    }

    @Test
    void sameReceiptAndAnotherObservationOfTheSameRefundCannotConsumeCapacityTwice() {
        var first = service.record(observation(ChannelRefundOutcome.Kind.SUCCEEDED, "event"));
        var replay = service.record(observation(ChannelRefundOutcome.Kind.SUCCEEDED, "event"));
        assertEquals(first.receiptId(), replay.receiptId());
        assertEquals(
                IGNORED,
                service.record(observation(ChannelRefundOutcome.Kind.SUCCEEDED, "other-event"))
                        .disposition());
        verify(locks, times(1)).update(any(), any(), any(), any(), any());
        verify(results, times(1)).insertClaim(any());
        verify(projections, times(1)).publish(any());
    }

    @Test
    void unknownKeepsItsOwnCapacityAndCannotRegressToAccepted() {
        service.record(observation(ChannelRefundOutcome.Kind.UNKNOWN, "unknown"));
        assertEquals(
                IGNORED,
                service.record(observation(ChannelRefundOutcome.Kind.ACCEPTED, "accepted"))
                        .disposition());
        assertEquals(RefundState.UNKNOWN, facts.get().refund().state());
    }

    @Test
    void definiteFailureReleasesTheHoldButDoesNotReallocateOrReopenTheFailedChild() {
        service.record(observation(ChannelRefundOutcome.Kind.FAILED_WITH_NO_REFUND, "failed"));
        assertEquals(
                CONFLICT,
                service.record(observation(ChannelRefundOutcome.Kind.SUCCEEDED, "late-success"))
                        .disposition());
        assertEquals("TERMINAL_FACT_CONFLICT", anomalies.getFirst().reasonCode());
        verify(results, never()).insertClaim(any());
    }

    @Test
    void changedFactsUnderTheSameReceiptBecomeADurableAnomaly() {
        service.record(observation(ChannelRefundOutcome.Kind.UNKNOWN, "event"));
        var result = service.record(observation(ChannelRefundOutcome.Kind.SUCCEEDED, "event"));
        assertEquals(CONFLICT, result.disposition());
        assertEquals("RECEIPT_FACTS_CONFLICT", anomalies.getFirst().reasonCode());
        assertEquals(1, receipts.size());
    }

    @Test
    void amountOrOriginalTransactionMismatchNeverConsumesMoney() {
        var original = observation(ChannelRefundOutcome.Kind.SUCCEEDED, "event");
        var changed = new RefundObservation(
                original.refundId(),
                original.original(),
                original.channelRefundNo(),
                "other-payment-transaction",
                original.kind(),
                original.amount(),
                original.channelRefundTransactionNo(),
                original.succeededAt(),
                original.source(),
                original.receiptKey(),
                original.sourceDigest(),
                null);
        assertEquals(CONFLICT, service.record(changed).disposition());
        assertEquals("REFUND_IDENTITY_MISMATCH", anomalies.getFirst().reasonCode());
        verify(locks, never()).update(any(), any(), any(), any(), any());
        verify(results, never()).insertClaim(any());
    }

    @Test
    void aRealRefundTransactionClaimedInAnotherTenantIsNotReused() {
        var o = observation(ChannelRefundOutcome.Kind.SUCCEEDED, "event");
        claim.set(new RefundTransactionClaim(
                "other-claim",
                "other-refund",
                o.original(),
                "other-request",
                o.originalChannelTransactionNo(),
                o.amount(),
                o.channelRefundTransactionNo(),
                o.succeededAt(),
                "other-receipt"));
        assertEquals(CONFLICT, service.record(o).disposition());
        assertEquals("REFUND_TRANSACTION_ALREADY_CLAIMED", anomalies.getFirst().reasonCode());
        verify(locks, never()).update(any(), any(), any(), any(), any());
    }

    @Test
    void verifiedObservationBeforeTheLocalSubmissionBoundaryIsRejected() {
        facts.set(RefundResultFixtures.initial());
        assertEquals(
                CONFLICT,
                service.record(observation(ChannelRefundOutcome.Kind.SUCCEEDED, "event"))
                        .disposition());
        assertEquals("OBSERVATION_BEFORE_SUBMISSION", anomalies.getFirst().reasonCode());
        verify(locks, never()).update(any(), any(), any(), any(), any());
    }

    @Test
    void snapshotFailureCannotCommitARefundFinancialTransition() {
        doThrow(new CommonException(DEPENDENCY_UNAVAILABLE)).when(projections).publish(any());
        assertThrows(
                CommonException.class, () -> service.record(observation(ChannelRefundOutcome.Kind.SUCCEEDED, "event")));
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
        verify(results, never()).insertReceipt(any());
        // Source-only boundary proof; real database rollback remains unverified.
    }

    @Test
    void receiptFailureAbortsTheWholeResultTransactionBoundary() {
        doThrow(new CommonException(CONCURRENT_UPDATE)).when(results).insertReceipt(any());
        assertThrows(
                CommonException.class, () -> service.record(observation(ChannelRefundOutcome.Kind.SUCCEEDED, "event")));
        assertEquals(0, manager.commits);
        assertEquals(1, manager.rollbacks);
        // Mock state is not a rollback proof. Real claim/child/request/capacity rollback still needs
        // PostgreSQL
        // acceptance.
    }

    @Test
    void localTransportUncertaintyIsNotAChannelReceiptOrRefundSuccess() {
        service.uncertain("refund");
        assertEquals(RefundState.UNKNOWN, facts.get().refund().state());
        verify(results, never()).insertReceipt(any());
        verify(results, never()).insertClaim(any());
    }

    @Test
    void acceptedTimeIsCommittedWithItsReceiptWithoutConfirmingRefundOrChangingCapacity() {
        var original = observation(ChannelRefundOutcome.Kind.ACCEPTED, "accepted");
        var observed = accepted(original, RefundResultFixtures.NOW.minusMinutes(1));
        when(acceptances.remember(any(), ArgumentMatchers.anyLong())).thenReturn(true);
        var result = service.record(observed);
        assertEquals(RefundState.PROCESSING, facts.get().refund().state());
        var order = Mockito.inOrder(results, acceptances);
        order.verify(results).insertReceipt(any());
        order.verify(acceptances)
                .remember(
                        eq(converter.toAcceptance(observed, result.receiptId())),
                        eq(facts.get().refund().version()));
    }

    @Test
    void metadataConflictRecordsAnomalyWithoutOverridingConfirmedFinancialOutcome() {
        var original = observation(ChannelRefundOutcome.Kind.SUCCEEDED, "accepted-success");
        var observed = accepted(original, RefundResultFixtures.NOW.minusMinutes(1));
        when(acceptances.remember(any(), ArgumentMatchers.anyLong())).thenReturn(false);
        var result = service.record(observed);
        assertEquals(APPLIED, result.disposition());
        assertEquals(RefundState.SUCCEEDED, facts.get().refund().state());
        assertTrue(anomalies.stream().anyMatch(value -> value.reasonCode().equals("REFUND_ACCEPTANCE_TIME_CONFLICT")));
    }

    @Test
    void acceptanceBeforeOriginalPaymentIsRejectedBeforeMetadataOrFinancialWrite() {
        var observed = accepted(
                observation(ChannelRefundOutcome.Kind.ACCEPTED, "too-early"),
                facts.get().originalSucceededAt().minusSeconds(1));
        assertEquals(CONFLICT, service.record(observed).disposition());
        Mockito.verifyNoInteractions(acceptances);
        verify(locks, never()).update(any(), any(), any(), any(), any());
        assertTrue(anomalies.stream().anyMatch(value -> value.reasonCode().equals("REFUND_ACCEPTANCE_TIME_MISMATCH")));
    }

    private RefundObservation accepted(RefundObservation value, LocalDateTime at) {
        return new RefundObservation(
                value.refundId(),
                value.original(),
                value.channelRefundNo(),
                value.originalChannelTransactionNo(),
                value.kind(),
                value.amount(),
                value.channelRefundTransactionNo(),
                value.succeededAt(),
                value.source(),
                value.receiptKey(),
                value.sourceDigest(),
                at);
    }
}
