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
package io.github.loadup.acquire.infrastructure.client;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.sun.net.httpserver.HttpServer;
import io.github.loadup.acquire.app.port.PaymentAcceptanceRequest;
import io.github.loadup.acquire.infrastructure.config.PaymentTransportProperties;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.Result;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpProperties;
import io.github.loadup.components.http.HttpServiceResponses;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.contracts.commercial.terms.AdmittedOrderTermsDTO;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentInputExpiryDTO;
import io.github.loadup.contracts.payment.PaymentInputExpiryDisposition;
import io.github.loadup.contracts.payment.PaymentInputLookupDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.contracts.payment.PaymentSettlementFactsDTO;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.client.command.PaymentExecuteCommand;
import io.github.loadup.payment.client.command.PaymentInputExpireCommand;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.payment.client.http.PaymentHttpService;
import io.github.loadup.payment.client.query.PaymentInputLookupQuery;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PaymentAcceptanceHttpClientTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-10-22T04:00:00Z"), ZoneId.systemDefault());
    final JsonMapper mapper = JsonUtil.customize(JsonMapper.builder()).build();
    final PaymentAcceptanceRequest request = new PaymentAcceptanceRequest(
            "payment",
            "order",
            "allocation",
            "admission",
            "merchant",
            100,
            "CNY",
            "a".repeat(64),
            new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
            null,
            null,
            "subject",
            OffsetDateTime.now(Clock.systemUTC()));
    final PaymentHttpService paymentHttp = mock(PaymentHttpService.class);

    PaymentAcceptanceHttpClient client;

    private static RuntimeException remoteFailure(String code) {
        var result = Arrays.stream(PaymentResultCodeEnum.values())
                .filter(value -> value.getCode().equals(code))
                .findFirst()
                .orElse(PaymentResultCodeEnum.ACTION_FORBIDDEN);
        return assertThrows(
                HttpCallException.class,
                () -> HttpServiceResponses.requiredData(new SuccessResponse<>(Result.buildFailure(result), null)));
    }

    @BeforeEach
    void setup() {
        client = new PaymentAcceptanceHttpClient(paymentHttp);
        doReturn(SuccessResponse.of(acceptedPayment())).when(paymentHttp).accept(any());
    }

    private PaymentExecutionDTO acceptedPayment() {
        return new PaymentExecutionDTO(
                "payment",
                "order",
                "allocation",
                100,
                "CNY",
                PaymentState.INIT,
                null,
                null,
                null,
                0,
                OffsetDateTime.now(clock));
    }

    @Test
    void namedPaymentClientSendsTheOriginalAcceptanceContract() throws Exception {
        var admission = new AdmittedOrderTermsDTO(
                "admission", "order", "merchant", 1200, "CNY", "contract", 1, 2, "snapshot", "b".repeat(64), null);
        var deadline = OffsetDateTime.parse("2030-01-01T00:00:00+08:00");
        var expected = new PaymentExecuteCommand(
                "payment",
                "order",
                "allocation",
                "admission",
                "merchant",
                100,
                "CNY",
                "a".repeat(64),
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
                "prepared-input",
                admission,
                "subject",
                deadline);
        var local = new PaymentAcceptanceRequest(
                "payment",
                "order",
                "allocation",
                "admission",
                "merchant",
                100,
                "CNY",
                "a".repeat(64),
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
                "prepared-input",
                admission,
                "subject",
                deadline);
        var authorization = new AtomicReference<String>();
        var method = new AtomicReference<String>();
        var body = new AtomicReference<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] response = mapper.writeValueAsBytes(SuccessResponse.of(acceptedPayment()));
        server.createContext(PaymentHttpService.ACCEPT_PATH, request -> {
            try (request) {
                authorization.set(request.getRequestHeaders().getFirst("Authorization"));
                method.set(request.getRequestMethod());
                body.set(mapper.readTree(request.getRequestBody()));
                request.getResponseHeaders().set("Content-Type", "application/json");
                request.sendResponseHeaders(200, response.length);
                request.getResponseBody().write(response);
            }
        });
        server.start();
        var target = new HttpProperties.Client(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                true,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                true,
                null,
                null,
                null);
        var routes = new HttpProperties(Map.of("payment", target));
        try (var http = new HttpTemplate(routes, RestClient::builder, mapper, null, null, null)) {
            var proxy = new PaymentHttpConfiguration()
                    .paymentHttpService(
                            http,
                            (service, audience) -> {
                                assertEquals("acquire", service);
                                assertEquals("payment", audience);
                                return "synthetic-service-token";
                            },
                            new PaymentTransportProperties("acquire", "payment"));
            var remote = new PaymentAcceptanceHttpClient(proxy);
            assertEquals("payment", remote.accept(local).paymentId());
            assertEquals("Bearer synthetic-service-token", authorization.get());
            assertEquals("POST", method.get());
            assertEquals(mapper.readTree(mapper.writeValueAsBytes(expected)), body.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void detailAndOutcomeUseTheTypedIdQuery() {
        var execution = new PaymentExecutionDTO(
                "payment",
                "order",
                "allocation",
                100,
                "CNY",
                PaymentState.INIT,
                null,
                null,
                null,
                0,
                OffsetDateTime.now(clock));
        doReturn(SuccessResponse.of(execution)).when(paymentHttp).detail(any());
        assertEquals("payment", client.detail("payment").paymentId());
        verify(paymentHttp).detail(eq(new IdQuery("payment")));
    }

    @Test
    void refundAuthorityReadsTheOrderSummaryThroughItsDedicatedOperation() {
        var summary = new OrderRefundSummaryEventDTO("order", "merchant", "CNY", 1000, 500, 3);
        doReturn(SuccessResponse.of(summary)).when(paymentHttp).refundSummary(any());
        assertEquals(summary, client.refundSummary("order"));
        verify(paymentHttp).refundSummary(eq(new IdQuery("order")));
    }

    @Test
    void eventAuthorityUsesTheRichFactsOperationInsteadOfDiscardingOperationAndPayee() {
        var payment = new PaymentExecutionDTO(
                "payment",
                "order",
                "allocation",
                100,
                "CNY",
                PaymentState.SUCCEEDED,
                "attempt",
                null,
                "proof",
                2,
                OffsetDateTime.now(clock));
        doReturn(SuccessResponse.of(new PaymentSettlementFactsDTO(payment, "operation", "merchant", false)))
                .when(paymentHttp)
                .facts(any());
        var facts = client.facts("payment");
        assertEquals("operation", facts.limitOperationId());
        assertEquals("merchant", facts.payeeMerchantId());
    }

    @Test
    void remoteBusinessAndTransportFailuresCannotMasqueradeAsAcceptance() {
        doThrow(remoteFailure(ACTION_FORBIDDEN.getCode()))
                .doThrow(new IllegalArgumentException("synthetic-secret"))
                .when(paymentHttp)
                .accept(any());
        for (int i = 0; i < 2; i++) {
            var failure = assertThrows(CommonException.class, () -> client.accept(request));
            assertSame(DEPENDENCY_UNAVAILABLE, failure.getResultCode());
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains("synthetic-secret"));
        }
    }

    @Test
    void aTimedOutAcceptanceIsUnavailableAndIsNotRetried() {
        doThrow(new HttpCallException(HttpCallException.Kind.TIMEOUT))
                .when(paymentHttp)
                .accept(any());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> client.accept(request))
                        .getResultCode());
        verify(paymentHttp, times(1)).accept(any());
    }

    @Test
    void anUnknownRemoteOutcomeIsUnavailableRatherThanAnAcceptance() {
        doThrow(remoteFailure(PaymentResultCodeEnum.OUTCOME_UNKNOWN.getCode()))
                .when(paymentHttp)
                .accept(any());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> client.accept(request))
                        .getResultCode());
    }

    @Test
    void outerTransactionsAreRejectedBeforeAnyNetworkRequest() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> client.accept(request))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(paymentHttp);
    }

    @Test
    void inputLookupUsesTypedHttpAndNeverTreatsTransportFailureAsInputAbsence() {
        var query = new PaymentInputLookupQuery(
                "payment",
                "order",
                "allocation",
                "merchant",
                100L,
                "CNY",
                "action",
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5));
        var absent = new PaymentInputLookupDTO(false, null);
        doReturn(SuccessResponse.of(new PaymentInputLookupDTO(false, null)))
                .when(paymentHttp)
                .inputLookup(any());
        assertEquals(absent, client.lookupInput(query));
        var remoteQuery = ArgumentCaptor.forClass(PaymentInputLookupQuery.class);
        verify(paymentHttp).inputLookup(remoteQuery.capture());
        assertEquals(query.paymentId(), remoteQuery.getValue().paymentId());
        assertEquals(query.allocationId(), remoteQuery.getValue().allocationId());
        doThrow(remoteFailure("PAYMENT_NOT_FOUND")).when(paymentHttp).inputLookup(any());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> client.lookupInput(query))
                        .getResultCode());
        doThrow(remoteFailure("PAYMENT_IDEMPOTENCY_CONFLICT")).when(paymentHttp).inputLookup(any());
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> client.lookupInput(query))
                        .getResultCode());
    }

    @Test
    void inputExpiryUsesItsTypedOperationAndFailureNeverFabricatesAClosure() {
        var expire = new PaymentInputExpireCommand(
                "input-ref",
                "payment",
                "order",
                "allocation",
                "merchant",
                100,
                "CNY",
                "action",
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5));
        var active = new PaymentInputExpiryDTO("payment", "order", PaymentInputExpiryDisposition.INPUT_ACTIVE, null);
        doReturn(SuccessResponse.of(new PaymentInputExpiryDTO(
                        "payment", "order", PaymentInputExpiryDisposition.INPUT_ACTIVE, null)))
                .when(paymentHttp)
                .inputExpire(any());
        assertEquals(active, client.expireInput(expire));
        var remoteExpire = ArgumentCaptor.forClass(PaymentInputExpireCommand.class);
        verify(paymentHttp).inputExpire(remoteExpire.capture());
        assertEquals("input-ref", remoteExpire.getValue().inputRef());
        assertEquals("payment", remoteExpire.getValue().paymentId());
        doThrow(remoteFailure("PAYMENT_NOT_FOUND")).when(paymentHttp).inputExpire(any());
        assertSame(
                DEPENDENCY_UNAVAILABLE,
                assertThrows(CommonException.class, () -> client.expireInput(expire))
                        .getResultCode());
        doThrow(remoteFailure("PAYMENT_IDEMPOTENCY_CONFLICT")).when(paymentHttp).inputExpire(any());
        assertSame(
                IDEMPOTENCY_CONFLICT,
                assertThrows(CommonException.class, () -> client.expireInput(expire))
                        .getResultCode());
    }
}
