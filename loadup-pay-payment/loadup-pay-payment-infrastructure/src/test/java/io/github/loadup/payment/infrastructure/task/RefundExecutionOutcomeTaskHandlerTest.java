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
package io.github.loadup.payment.infrastructure.task;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.client.http.RefundExecutionOutcomeHttpService;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.task.TaskExecution;
import io.github.loadup.components.task.TaskStatus;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.payment.app.service.RefundExecutionEvents;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RefundExecutionOutcomeTaskHandlerTest {
    static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 21, 10, 0);
    static final Clock CLOCK = Clock.fixed(NOW.atZone(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC);
    static final Duration BUDGET = Duration.ofMillis(29_750);
    static final ChannelRefundExecutionDTO RESULT = new ChannelRefundExecutionDTO(
            "execution",
            "allocation",
            "request",
            "order",
            "payment",
            "merchant",
            100,
            "CNY",
            RefundState.PROCESSING,
            1,
            null,
            null);

    final HttpTemplate http = mock(HttpTemplate.class);
    final RefundExecutionOutcomeHttpService acquire = mock(RefundExecutionOutcomeHttpService.class);
    final RefundExecutionOutcomeTaskHandler handler = new RefundExecutionOutcomeTaskHandler(acquire, http, CLOCK);
    final AtomicBoolean inDeadline = new AtomicBoolean();

    @BeforeEach
    void setup() {
        doAnswer(invocation -> {
                    inDeadline.set(true);
                    try {
                        return ((Supplier<?>) invocation.getArgument(1)).get();
                    } finally {
                        inDeadline.set(false);
                    }
                })
                .when(http)
                .withDeadline(any(), any());
    }

    TaskExecution task(LocalDateTime leaseUntil) {
        return new TaskExecution(
                "task-id",
                RefundExecutionEvents.TYPE,
                "execution.1",
                null,
                TaskStatus.RUNNING,
                1,
                8,
                leaseUntil,
                null,
                JsonUtil.toJson(RESULT),
                NOW.toInstant(ZoneOffset.UTC),
                null);
    }

    @Test
    void sendsTheRefundOutcomeInsideTheRemainingLeaseBudget() {
        when(acquire.accept(any())).thenAnswer(invocation -> {
            assertTrue(inDeadline.get());
            assertEquals(RESULT, invocation.getArgument(0));
            return ServiceResult.success("allocation");
        });

        handler.handle(task(NOW.plusSeconds(30)));

        verify(http).withDeadline(eq(BUDGET), any());
        verify(acquire).accept(RESULT);
    }

    @Test
    void missingOrInsufficientLeaseDoesNotSendTheOutcome() {
        var missingLease = assertThrows(CommonException.class, () -> handler.handle(task(null)));
        assertSame(INVALID_STATE, missingLease.getResultCode());
        var insufficientLease =
                assertThrows(CommonException.class, () -> handler.handle(task(NOW.plusNanos(250_000_000L))));
        assertSame(DEPENDENCY_UNAVAILABLE, insufficientLease.getResultCode());
        verifyNoInteractions(http, acquire);
    }

    @Test
    void wrongAcknowledgementFailsWithoutRewritingTheReceiptIdentity() {
        when(acquire.accept(any())).thenReturn(ServiceResult.success("other-allocation"));
        var failure = assertThrows(CommonException.class, () -> handler.handle(task(NOW.plusSeconds(30))));
        assertSame(DEPENDENCY_UNAVAILABLE, failure.getResultCode());
    }

    @Test
    void downstreamFailureIsNotWrappedByTheDeadline() {
        var failure = new IllegalStateException("acquire unavailable");
        when(acquire.accept(any())).thenThrow(failure);
        var thrown = assertThrows(IllegalStateException.class, () -> handler.handle(task(NOW.plusSeconds(30))));
        assertSame(failure, thrown);
    }
}
