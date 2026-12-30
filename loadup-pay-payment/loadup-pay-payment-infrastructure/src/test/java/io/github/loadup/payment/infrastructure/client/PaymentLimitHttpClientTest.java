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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.contracts.payment.limit.LimitReleaseDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationDTO;
import io.github.loadup.contracts.payment.limit.LimitReservationState;
import io.github.loadup.limitcenter.client.command.LimitConfirmCommand;
import io.github.loadup.limitcenter.client.command.LimitReleaseCommand;
import io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.payment.app.port.LimitConfirmRequest;
import io.github.loadup.payment.app.port.LimitReleaseRequest;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentLimitHttpClientTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-10-23T04:00:00Z"), ZoneId.systemDefault());
    final LimitCenterHttpService limitCenterHttp = mock(LimitCenterHttpService.class);
    final HttpTemplate http = mock(HttpTemplate.class);
    final LimitConfirmRequest confirm = new LimitConfirmRequest(
            "operation", "payment", 2, "evidence", "evidence", 1000, "CNY", OffsetDateTime.now(clock), null);
    final LimitReleaseRequest release =
            new LimitReleaseRequest("operation", "payment", 2, "evidence", "evidence", "PAYMENT_FAILED", null);

    PaymentLimitHttpClient client;

    LimitReservationDTO confirmed() {
        return new LimitReservationDTO(
                "reservation",
                "operation",
                "payment",
                LimitReservationState.CONFIRMED,
                "policy",
                1,
                OffsetDateTime.now(clock),
                2);
    }

    @BeforeEach
    void setup() {
        doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get())
                .when(http)
                .withDeadline(any(), any());
        client = new PaymentLimitHttpClient(limitCenterHttp, http, new RemoteContractConverterImpl());
        doAnswer(invocation -> {
                    return ServiceResult.success(confirmed());
                })
                .when(limitCenterHttp)
                .confirm(any());
        doAnswer(invocation -> {
                    return ServiceResult.success(
                            new LimitReleaseDTO("operation", "payment", true, null, 2, "evidence"));
                })
                .when(limitCenterHttp)
                .release(any());
    }

    @Test
    void confirmUsesTheConfiguredOperationAndOriginalTypedCommand() {
        assertEquals(
                LimitReservationState.CONFIRMED,
                client.confirm(confirm, Duration.ofSeconds(2)).state());
        verify(limitCenterHttp)
                .confirm(eq(new LimitConfirmCommand(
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
        var ack = client.release(release, Duration.ofSeconds(2));
        assertTrue(ack.fenced());
        assertNull(ack.reservation());
        assertEquals(2, ack.paymentVersion());
        verify(limitCenterHttp)
                .release(eq(new LimitReleaseCommand(
                        "operation", "payment", 2, "evidence", "evidence", "PAYMENT_FAILED", null)));
    }

    @Test
    void forwardsCallerBudgetToTheNamedClientDeadline() {
        client.confirm(confirm, Duration.ofMillis(750));
        verify(http).withDeadline(eq(Duration.ofMillis(750)), any());
        client.release(release, Duration.ofMillis(500));
        verify(http).withDeadline(eq(Duration.ofMillis(500)), any());
    }

    @Test
    void limitRejectionCannotBeInterpretedAsSuccessfulSettlement() {
        doAnswer(invocation -> ServiceResult.failure(LimitCenterResultCodeEnum.EXCEEDED))
                .when(limitCenterHttp)
                .confirm(any());
        assertSame(
                PaymentResultCodeEnum.LIMIT_EXCEEDED,
                assertThrows(CommonException.class, () -> client.confirm(confirm, Duration.ofSeconds(2)))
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
            doAnswer(invocation -> ServiceResult.failure(remote))
                    .when(limitCenterHttp)
                    .confirm(any());
            var failure = assertThrows(CommonException.class, () -> client.confirm(confirm, Duration.ofSeconds(2)));
            assertSame(local, failure.getResultCode());
            assertInstanceOf(RemoteBusinessException.class, failure.getCause());
        });
        var invalid = new IllegalStateException("loadup-result-code=LIMIT_EXCEEDED");
        doAnswer(invocation -> {
                    throw invalid;
                })
                .when(limitCenterHttp)
                .confirm(any());
        var wrapped = assertThrows(CommonException.class, () -> client.confirm(confirm, Duration.ofSeconds(2)));
        assertSame(DEPENDENCY_UNAVAILABLE, wrapped.getResultCode());
        assertSame(invalid, wrapped.getCause());
        assertFalse(wrapped.toString().contains("loadup-result-code"));
    }

    @Test
    void callOutcomeFailuresKeepTheirClassification() {
        for (var kind : HttpCallException.Kind.values()) {
            var failure = new HttpCallException(kind);
            doAnswer(invocation -> {
                        throw failure;
                    })
                    .when(limitCenterHttp)
                    .confirm(any());
            var thrown = assertThrows(HttpCallException.class, () -> client.confirm(confirm, Duration.ofSeconds(2)));
            assertSame(failure, thrown);
            assertSame(kind, thrown.getKind());
        }
    }

    @Test
    void localTransactionCannotRemainOpenAcrossTheSettlementCall() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> client.release(release, Duration.ofSeconds(2)))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(http, limitCenterHttp);
    }
}
