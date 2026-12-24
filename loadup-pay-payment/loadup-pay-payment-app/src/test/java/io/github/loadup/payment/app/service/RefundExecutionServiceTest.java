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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.payment.app.model.RefundResultApplication;
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.model.RefundReceiptDisposition;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.RefundObservation;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class RefundExecutionServiceTest {
    private final ChannelRefundExecutionGateway executions = mock(ChannelRefundExecutionGateway.class);
    private final PaymentChannelGateway channel = mock(PaymentChannelGateway.class);
    private final RefundResultService results = mock(RefundResultService.class);
    private final RefundExecutionEvents events = mock(RefundExecutionEvents.class);
    private final PaymentAcceptanceServiceTest.UnitTransactions manager =
            new PaymentAcceptanceServiceTest.UnitTransactions();
    private final RefundExecutionService service = new RefundExecutionService(
            new StaticListableBeanFactory(Map.of("channel", channel)).getBeanProvider(PaymentChannelGateway.class),
            executions,
            results,
            new PaymentAcceptanceTransactions(manager),
            events,
            Clock.fixed(BusinessTime.external(RefundResultFixtures.NOW).toInstant(), BusinessTime.zone()));

    @Test
    void firstSubmissionIsFencedAndRecoveryUsesTheSameProviderRequest() {
        var state = new AtomicReference<>(RefundResultFixtures.initial());
        var prepared = state.get().prepared();
        when(executions.lock("refund")).thenAnswer(invocation -> state.get());
        when(channel.canRefund(prepared)).thenReturn(true);
        doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    state.set(RefundResultFixtures.update(
                            call.getArgument(0),
                            call.getArgument(1),
                            call.getArgument(2),
                            call.getArgument(3),
                            call.getArgument(4)));
                    return null;
                })
                .when(executions)
                .update(any(), any(), any(), any(), any());
        var first = RefundResultFixtures.observation(
                ChannelRefundOutcome.Kind.ACCEPTED, "first", RefundObservation.Source.SUBMIT_RESPONSE);
        when(channel.submitRefund(prepared)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(RefundState.PROCESSING, state.get().refund().state());
            return first;
        });
        var query = RefundResultFixtures.observation(
                ChannelRefundOutcome.Kind.UNKNOWN, "query", RefundObservation.Source.QUERY_RESPONSE);
        when(channel.recoverRefund(prepared)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return query;
        });
        when(results.record(any()))
                .thenReturn(new RefundResultApplication(RefundReceiptDisposition.IGNORED, "receipt"));

        service.progress("refund");
        service.progress("refund");

        when(results.requiresQueryOnly(state.get())).thenReturn(true);
        when(channel.queryRefund(prepared)).thenReturn(query);
        service.progress("refund");
        verify(channel).queryRefund(prepared);
        verify(channel).submitRefund(prepared);
        verify(channel).recoverRefund(prepared);
        verify(results).record(first);
        verify(results, Mockito.times(2)).record(query);
        verify(events).publish(state.get().snapshot());
    }

    @Test
    void lossOfTheFirstResponseMarksTheSameExecutionUncertain() {
        var initial = RefundResultFixtures.initial();
        when(executions.lock("refund")).thenReturn(initial);
        when(channel.canRefund(initial.prepared())).thenReturn(true);
        when(channel.submitRefund(initial.prepared())).thenThrow(new CommonException(DEPENDENCY_UNAVAILABLE));
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> service.progress("refund"))
                        .getResultCode());
        verify(results).uncertain("refund");
    }
}
