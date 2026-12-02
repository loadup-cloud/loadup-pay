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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.loadup.acquire.client.dto.PaymentOutcomeAckDTO;
import io.github.loadup.acquire.client.http.AcquireHttpService;
import io.github.loadup.commons.enums.CommonResultCodeEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.result.Result;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentOutcomeEventDTO;
import io.github.loadup.contracts.event.payment.PaymentState;
import io.github.loadup.payment.app.model.acquire.dto.FeeRefundAckDTO;
import io.github.loadup.payment.infrastructure.converter.RemoteContractConverter;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentAcquireHttpClientTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-10-23T04:00:00Z"), ZoneId.systemDefault());
    final AcquireHttpService acquireHttp = mock(AcquireHttpService.class);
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
        var contracts = remoteContracts();
        client = new PaymentAcquireHttpClient(acquireHttp, contracts);
        doAnswer(invocation -> {
                    return SuccessResponse.of(
                            new PaymentOutcomeAckDTO("delivery", "proof", "payment", 2, "proof", 3, true));
                })
                .when(acquireHttp)
                .paymentOutcome(any());
    }

    private RemoteContractConverter remoteContracts() {
        var reference = new AtomicReference<RemoteContractConverter>();
        new ApplicationContextRunner()
                .withInitializer(context -> ((BeanDefinitionRegistry) context.getBeanFactory())
                        .registerBeanDefinition(
                                "remoteContractConverter", new RootBeanDefinition(remoteContractConverterType())))
                .run(context -> reference.set(context.getBean(RemoteContractConverter.class)));
        return reference.get();
    }

    @SuppressWarnings("unchecked")
    private Class<? extends RemoteContractConverter> remoteContractConverterType() {
        try {
            return (Class<? extends RemoteContractConverter>)
                    Class.forName(RemoteContractConverter.class.getName() + "Impl");
        } catch (ClassNotFoundException missingGeneratedMapper) {
            throw new IllegalStateException(
                    "Generated RemoteContractConverter implementation is unavailable", missingGeneratedMapper);
        }
    }

    @Test
    void sendsTheOriginalEnvelope() {
        assertTrue(client.accept(event).accepted());
        verify(acquireHttp).paymentOutcome(any());
    }

    @Test
    void feeTargetUsesItsOwnTypedOperation() {
        var fee = new EventEnvelope<>(
                "fee-delivery",
                "fee-business",
                "payment",
                "pay.payment.refund.fee.v1",
                1,
                "order",
                3,
                OffsetDateTime.now(clock),
                new OrderRefundSummaryEventDTO("order", "merchant", "CNY", 1000, 0, 3));
        var ack = new FeeRefundAckDTO("fee-delivery", "fee-business", "order", 3, 4, true);
        doAnswer(invocation -> SuccessResponse.of(new io.github.loadup.acquire.client.dto.FeeRefundAckDTO(
                        "fee-delivery", "fee-business", "order", 3, 4, true)))
                .when(acquireHttp)
                .feeRefund(any());
        assertEquals(ack, client.acceptFeeRefund(fee));
        verify(acquireHttp).feeRefund(any());
    }

    @Test
    void transportFailureDoesNotBecomeAValidSemanticAck() {
        doAnswer(invocation -> new SuccessResponse<>(Result.buildFailure(CommonResultCodeEnum.ACCESS_DENIED), null))
                .when(acquireHttp)
                .paymentOutcome(any());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> client.accept(event)).getResultCode());
    }

    @Test
    void outerTransactionCannotRemainOpenDuringTheCrossServiceCall() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> client.accept(event))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(acquireHttp);
    }
}
