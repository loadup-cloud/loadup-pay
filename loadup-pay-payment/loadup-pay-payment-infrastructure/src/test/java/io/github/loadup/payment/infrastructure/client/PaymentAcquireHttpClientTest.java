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
package io.github.loadup.payment.infrastructure.client;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.loadup.acquire.client.http.AcquireHttpService;
import io.github.loadup.commons.enums.CommonResultCodeEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.contracts.event.payment.PaymentOutcomeEventDTO;
import io.github.loadup.contracts.payment.PaymentOutcomeAckDTO;
import io.github.loadup.contracts.payment.PaymentState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentAcquireHttpClientTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-10-23T04:00:00Z"), ZoneId.systemDefault());
    final AcquireHttpService acquireHttp = mock(AcquireHttpService.class);
    final HttpTemplate http = mock(HttpTemplate.class);
    final EventEnvelope<PaymentOutcomeEventDTO> event = new EventEnvelope<>(
            "delivery",
            "proof",
            "payment",
            "pay.payment.outcome.acquire.v1",
            1,
            "payment",
            2,
            OffsetDateTime.now(clock),
            new PaymentOutcomeEventDTO(
                    "payment",
                    "order",
                    "allocation",
                    "operation",
                    "merchant",
                    1000,
                    "CNY",
                    PaymentState.SUCCEEDED,
                    2,
                    "proof",
                    false,
                    null));

    PaymentAcquireHttpClient client;

    @BeforeEach
    void setup() {
        doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get())
                .when(http)
                .withDeadline(any(), any());
        client = new PaymentAcquireHttpClient(acquireHttp, http);
        doAnswer(invocation -> {
                    return ServiceResult.success(
                            new PaymentOutcomeAckDTO("delivery", "proof", "payment", 2, "proof", 3, true));
                })
                .when(acquireHttp)
                .paymentOutcome(any());
    }

    @Test
    void sendsTheOriginalEnvelope() {
        assertTrue(client.accept(event, Duration.ofSeconds(2)).accepted());
        verify(acquireHttp).paymentOutcome(any());
    }

    @Test
    void forwardsCallerBudgetToTheNamedClientDeadline() {
        client.accept(event, Duration.ofMillis(750));
        verify(http).withDeadline(eq(Duration.ofMillis(750)), any());
    }

    @Test
    void transportFailureDoesNotBecomeAValidSemanticAck() {
        doAnswer(invocation -> ServiceResult.failure(CommonResultCodeEnum.ACCESS_DENIED))
                .when(acquireHttp)
                .paymentOutcome(any());
        var businessFailure = assertThrows(CommonException.class, () -> client.accept(event, Duration.ofSeconds(2)));
        assertSame(DEPENDENCY_UNAVAILABLE, businessFailure.getResultCode());
        assertInstanceOf(RemoteBusinessException.class, businessFailure.getCause());

        var timeout = new HttpCallException(HttpCallException.Kind.TIMEOUT);
        doAnswer(invocation -> {
                    throw timeout;
                })
                .when(acquireHttp)
                .paymentOutcome(any());
        var transportFailure = assertThrows(HttpCallException.class, () -> client.accept(event, Duration.ofSeconds(2)));
        assertSame(timeout, transportFailure);
        assertSame(HttpCallException.Kind.TIMEOUT, transportFailure.getKind());
    }

    @Test
    void outerTransactionCannotRemainOpenDuringTheCrossServiceCall() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> client.accept(event, Duration.ofSeconds(2)))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(http, acquireHttp);
    }
}
