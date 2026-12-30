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
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.loadup.acquire.app.security.AcquireActor;
import io.github.loadup.acquire.infrastructure.security.DelegatedCredentialResolver;
import io.github.loadup.commons.enums.CommonResultCodeEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.contracts.commercial.admission.AdmissionDecision;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionAuthorizeCommand;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionDTO;
import io.github.loadup.merchantcenter.client.contract.http.OrderAdmissionHttpService;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class OrderAdmissionHttpClientTest {
    static final String TOKEN = "aGVhZGVy.eyJzdWIiOiJhY3F1aXJlIn0.c2lnbmF0dXJl";
    final OrderAdmissionHttpService admissionHttp = mock(OrderAdmissionHttpService.class);
    final HttpTemplate http = mock(HttpTemplate.class);
    final AcquireActor actor = new AcquireActor("a".repeat(64), Set.of());
    final OrderAdmissionAuthorizeCommand command =
            new OrderAdmissionAuthorizeCommand("order", "merchant", "scope", "b".repeat(64), 100, "CNY", null, null);

    OrderAdmissionHttpClient client;

    @BeforeEach
    void setup() {
        authenticate(TOKEN);
        doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get())
                .when(http)
                .withDeadline(any(), any());
        client = new OrderAdmissionHttpClient(admissionHttp, new DelegatedCredentialResolver(() -> actor), http);
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    private void authenticate(String token) {
        var jwt = Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject("app")
                .claim("principal_type", "MERCHANT_APP")
                .claim("merchant_id", "merchant")
                .claim("aud", List.of("acquire"))
                .build();
        SecurityContextHolder.getContext()
                .setAuthentication(UsernamePasswordAuthenticationToken.authenticated("verified", jwt, List.of()));
    }

    @Test
    void propagatesTheDelegatedTokenPerHttpRequest() {
        var expectedToken = new AtomicReference<>(TOKEN);
        doAnswer(invocation -> {
                    assertEquals("Bearer " + expectedToken.get(), invocation.getArgument(0, String.class));
                    return ServiceResult.success(new OrderAdmissionDTO(
                            "admission",
                            "order",
                            "merchant",
                            AdmissionDecision.DENIED,
                            "PRODUCT_CONTRACT_UNAVAILABLE",
                            "b".repeat(64),
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null));
                })
                .when(admissionHttp)
                .authorize(anyString(), any());
        var result = client.authorize(command);
        assertEquals("order", result.orderId());
        assertEquals("PRODUCT_CONTRACT_UNAVAILABLE", result.reasonCode());
        var request = ArgumentCaptor.forClass(OrderAdmissionAuthorizeCommand.class);
        Mockito.verify(admissionHttp).authorize(eq("Bearer " + TOKEN), request.capture());
        assertEquals("order", request.getValue().orderId());
        assertEquals("merchant", request.getValue().payeeMerchantId());
        assertEquals("scope", request.getValue().productId());

        expectedToken.set("synthetic-rotated-caller-token");
        authenticate(expectedToken.get());
        client.authorize(command);
        Mockito.verify(admissionHttp).authorize(eq("Bearer " + expectedToken.get()), any());
        verify(http, Mockito.times(2)).withDeadline(eq(Duration.ofSeconds(6)), any());
    }

    @Test
    void deadlineFailureIsADependencyFailureRatherThanAnUnboundedCall() {
        doThrow(new HttpCallException(HttpCallException.Kind.TIMEOUT))
                .when(http)
                .withDeadline(any(), any());
        var failure = assertThrows(HttpCallException.class, () -> client.authorize(command));
        assertSame(HttpCallException.Kind.TIMEOUT, failure.getKind());
        verifyNoInteractions(admissionHttp);
    }

    @Test
    void authenticationFailureIsADependencyFailureRatherThanAPersistableContractDenial() {
        doAnswer(invocation -> {
                    return ServiceResult.failure(CommonResultCodeEnum.UNAUTHENTICATED);
                })
                .when(admissionHttp)
                .authorize(anyString(), any());
        var failure = assertThrows(CommonException.class, () -> client.authorize(command));
        assertSame(DEPENDENCY_UNAVAILABLE, failure.getResultCode());
        assertInstanceOf(RemoteBusinessException.class, failure.getCause());
    }

    @Test
    void malformedResponseDoesNotExposeTheBodyOrToken() {
        doAnswer(invocation -> {
                    throw new IllegalArgumentException("synthetic-secret payload");
                })
                .when(admissionHttp)
                .authorize(anyString(), any());
        var failure = assertThrows(CommonException.class, () -> client.authorize(command));
        assertSame(DEPENDENCY_UNAVAILABLE, failure.getResultCode());
        assertFalse(failure.toString().contains("synthetic-secret"));
        assertInstanceOf(IllegalArgumentException.class, failure.getCause());
    }

    @Test
    void missingCurrentDelegatedCredentialPreventsAnyNetworkRequest() {
        SecurityContextHolder.clearContext();
        assertSame(
                ACTION_FORBIDDEN,
                assertThrows(CommonException.class, () -> client.authorize(command))
                        .getResultCode());
        verifyNoInteractions(admissionHttp);
    }

    @Test
    void networkCannotJoinTheLocalCreationTransaction() {
        SecurityContextHolder.clearContext();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> client.authorize(command))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(admissionHttp);
    }
}
