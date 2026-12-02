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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.Result;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.limitcenter.client.dto.LimitReleaseDTO;
import io.github.loadup.limitcenter.client.dto.LimitReservationDTO;
import io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.payment.app.model.limitcenter.command.LimitConfirmCommand;
import io.github.loadup.payment.app.model.limitcenter.command.LimitRefundRestoreCommand;
import io.github.loadup.payment.app.model.limitcenter.command.LimitReleaseCommand;
import io.github.loadup.payment.app.model.limitcenter.dto.LimitRestoreDTO;
import io.github.loadup.payment.app.model.limitcenter.enums.LimitReservationState;
import io.github.loadup.payment.app.model.limitcenter.enums.LimitRestoreResult;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.payment.infrastructure.converter.RemoteContractConverter;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentLimitHttpClientTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-10-23T04:00:00Z"), ZoneId.systemDefault());
    final LimitCenterHttpService limitCenterHttp = mock(LimitCenterHttpService.class);
    final LimitConfirmCommand confirm = new LimitConfirmCommand(
            "operation", "payment", 2, "evidence", "evidence", 1000, "CNY", OffsetDateTime.now(clock), null);
    final LimitReleaseCommand release =
            new LimitReleaseCommand("operation", "payment", 2, "evidence", "evidence", "PAYMENT_FAILED", null);
    final LimitRefundRestoreCommand refundRestore = new LimitRefundRestoreCommand(
            "operation", "payment", "refund", 3, "refund-event", 1000, 1500, "CNY", "refund-evidence", null);

    PaymentLimitHttpClient client;

    LimitReservationDTO confirmed() {
        return new LimitReservationDTO(
                "reservation",
                "operation",
                "payment",
                io.github.loadup.limitcenter.client.enums.LimitReservationState.CONFIRMED,
                "policy",
                1,
                OffsetDateTime.now(clock),
                2);
    }

    @BeforeEach
    void setup() {
        var contracts = remoteContracts();
        client = new PaymentLimitHttpClient(limitCenterHttp, contracts);
        doAnswer(invocation -> {
                    return SuccessResponse.of(confirmed());
                })
                .when(limitCenterHttp)
                .confirm(any());
        doAnswer(invocation -> {
                    return SuccessResponse.of(new LimitReleaseDTO("operation", "payment", true, null, 2, "evidence"));
                })
                .when(limitCenterHttp)
                .release(any());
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
    void confirmUsesTheConfiguredOperationAndOriginalTypedCommand() {
        assertEquals(LimitReservationState.CONFIRMED, client.confirm(confirm).state());
        verify(limitCenterHttp)
                .confirm(eq(new io.github.loadup.limitcenter.client.command.LimitConfirmCommand(
                        "operation",
                        "payment",
                        2,
                        "evidence",
                        "evidence",
                        1000,
                        "CNY",
                        OffsetDateTime.now(clock),
                        null)));
    }

    @Test
    void releaseDecodesAFencedReceiptWithoutFabricatingAReservation() {
        var ack = client.release(release);
        assertTrue(ack.fenced());
        assertNull(ack.reservation());
        assertEquals(2, ack.paymentVersion());
        verify(limitCenterHttp)
                .release(eq(new io.github.loadup.limitcenter.client.command.LimitReleaseCommand(
                        "operation", "payment", 2, "evidence", "evidence", "PAYMENT_FAILED", null)));
    }

    @Test
    void refundRestoreUsesItsNamedOperationAndOriginalTypedCommand() {
        var ack = new LimitRestoreDTO(
                "operation",
                "payment",
                "refund",
                3,
                "refund-event",
                "refund-evidence",
                1500,
                1500,
                4,
                LimitRestoreResult.RESTORED,
                1000,
                true);
        doAnswer(invocation -> {
                    return SuccessResponse.of(new io.github.loadup.limitcenter.client.dto.LimitRestoreDTO(
                            "operation",
                            "payment",
                            "refund",
                            3,
                            "refund-event",
                            "refund-evidence",
                            1500,
                            1500,
                            4,
                            io.github.loadup.limitcenter.client.enums.LimitRestoreResult.RESTORED,
                            1000,
                            true));
                })
                .when(limitCenterHttp)
                .restoreRefund(any());
        assertEquals(ack, client.restoreRefund(refundRestore));
        verify(limitCenterHttp)
                .restoreRefund(eq(new io.github.loadup.limitcenter.client.command.LimitRefundRestoreCommand(
                        "operation",
                        "payment",
                        "refund",
                        3,
                        "refund-event",
                        1000,
                        1500,
                        "CNY",
                        "refund-evidence",
                        null)));
    }

    @Test
    void limitRejectionCannotBeInterpretedAsSuccessfulSettlement() {
        doAnswer(invocation -> new SuccessResponse<>(Result.buildFailure(LimitCenterResultCodeEnum.EXCEEDED), null))
                .when(limitCenterHttp)
                .confirm(any());
        assertSame(
                PaymentResultCodeEnum.LIMIT_EXCEEDED,
                assertThrows(CommonException.class, () -> client.confirm(confirm))
                        .getResultCode());
    }

    @Test
    void onlyTheExistingLimitFailureWhitelistIsMappedToLocalBusinessCodes() {
        var mappings = Map.of(
                LimitCenterResultCodeEnum.EXCEEDED, PaymentResultCodeEnum.LIMIT_EXCEEDED,
                LimitCenterResultCodeEnum.RESERVATION_EXPIRED, PaymentResultCodeEnum.LIMIT_RESERVATION_EXPIRED,
                LimitCenterResultCodeEnum.EXECUTION_FENCED, PaymentResultCodeEnum.EXECUTION_FENCED,
                LimitCenterResultCodeEnum.IDEMPOTENCY_CONFLICT, PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT,
                LimitCenterResultCodeEnum.ACTION_FORBIDDEN, DEPENDENCY_UNAVAILABLE);
        mappings.forEach((remote, local) -> {
            doAnswer(invocation -> new SuccessResponse<>(Result.buildFailure(remote), null))
                    .when(limitCenterHttp)
                    .confirm(any());
            assertSame(
                    local,
                    assertThrows(CommonException.class, () -> client.confirm(confirm))
                            .getResultCode());
        });
        doAnswer(invocation -> {
                    throw new IllegalStateException("loadup-result-code=LIMIT_EXCEEDED");
                })
                .when(limitCenterHttp)
                .confirm(any());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> client.confirm(confirm))
                        .getResultCode());
    }

    @Test
    void localTransactionCannotRemainOpenAcrossTheSettlementCall() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> client.release(release))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(limitCenterHttp);
    }

    @Test
    void refundRestoreCannotRunInsideAnOuterTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> client.restoreRefund(refundRestore))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(limitCenterHttp);
    }
}
