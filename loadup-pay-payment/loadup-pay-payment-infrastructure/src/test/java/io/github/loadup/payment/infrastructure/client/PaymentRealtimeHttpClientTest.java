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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.loadup.commons.enums.CommonResultCodeEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.commons.result.Result;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.PaymentState;
import io.github.loadup.contracts.event.payment.RefundSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.payment.app.model.realtime.dto.ProjectionAckDTO;
import io.github.loadup.payment.infrastructure.converter.RemoteContractConverter;
import io.github.loadup.realtime.client.http.RealtimeHttpService;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentRealtimeHttpClientTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-10-23T04:00:00Z"), BusinessTime.zone());
    final RealtimeHttpService realtimeHttp = mock(RealtimeHttpService.class);
    final EventEnvelope<PaymentSnapshotEventDTO> event = new EventEnvelope<>(
            "delivery",
            "proof",
            "payment",
            "pay.payment.snapshot.realtime.v1",
            1,
            "payment",
            2,
            OffsetDateTime.now(clock),
            new PaymentSnapshotEventDTO(
                    "payment",
                    "order",
                    "merchant",
                    1000,
                    "CNY",
                    PaymentState.SUCCEEDED,
                    PaymentBrand.WECHAT,
                    AccessMode.DIRECT,
                    OffsetDateTime.now(clock),
                    OffsetDateTime.now(clock),
                    2));

    PaymentRealtimeHttpClient client;

    @BeforeEach
    void setup() {
        var contracts = remoteContracts();
        client = new PaymentRealtimeHttpClient(realtimeHttp, contracts);
        doAnswer(invocation -> {
                    return SuccessResponse.of(new io.github.loadup.realtime.client.dto.ProjectionAckDTO(
                            "delivery", "proof", "payment", "payment", 2, 2, "APPLIED", true));
                })
                .when(realtimeHttp)
                .payment(any());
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
    void usesTheNamedProjectionOperationAndTypedAck() {
        assertTrue(client.apply(event).accepted());
        verify(realtimeHttp).payment(any());
    }

    @Test
    void childAndMonetarySummaryUseTheirIndependentNamedOperations() {
        var at = OffsetDateTime.now(clock);
        var refund = new EventEnvelope<>(
                "refund-delivery",
                "refund-change",
                "payment",
                "pay.payment.refund.realtime.v1",
                1,
                "refund",
                0,
                at,
                new RefundSnapshotEventDTO(
                        "refund",
                        "request",
                        "payment",
                        "order",
                        "merchant",
                        1000,
                        "CNY",
                        RefundState.INIT,
                        at,
                        null,
                        0));
        var summary = new EventEnvelope<>(
                "summary-delivery",
                "summary-change",
                "payment",
                "pay.payment.refund-summary.realtime.v1",
                1,
                "order",
                1,
                at,
                new OrderRefundSummaryEventDTO("order", "merchant", "CNY", 0, 1000, 1));
        var refundAck =
                new ProjectionAckDTO("refund-delivery", "refund-change", "payment", "refund", 0, 0, "APPLIED", true);
        var summaryAck =
                new ProjectionAckDTO("summary-delivery", "summary-change", "payment", "order", 1, 1, "APPLIED", true);
        doAnswer(invocation -> SuccessResponse.of(new io.github.loadup.realtime.client.dto.ProjectionAckDTO(
                        "refund-delivery", "refund-change", "payment", "refund", 0, 0, "APPLIED", true)))
                .when(realtimeHttp)
                .refund(any());
        doAnswer(invocation -> SuccessResponse.of(new io.github.loadup.realtime.client.dto.ProjectionAckDTO(
                        "summary-delivery", "summary-change", "payment", "order", 1, 1, "APPLIED", true)))
                .when(realtimeHttp)
                .refundSummary(any());
        assertEquals(refundAck, client.applyRefund(refund));
        assertEquals(summaryAck, client.applyRefundSummary(summary));
        verify(realtimeHttp).refund(any());
        verify(realtimeHttp).refundSummary(any());
    }

    @Test
    void localTransactionCannotContainTheProjectionNetworkCall() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(CommonException.class, () -> client.apply(event));
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(realtimeHttp);
    }

    @Test
    void businessFailureIsNotProjectedAsSuccess() {
        doAnswer(invocation -> new SuccessResponse<>(Result.buildFailure(CommonResultCodeEnum.CONFLICT), null))
                .when(realtimeHttp)
                .payment(any());
        assertThrows(CommonException.class, () -> client.apply(event));
    }
}
