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
package io.github.loadup.productcenter.infrastructure.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.merchantcenter.client.dto.MerchantEligibilityDTO;
import io.github.loadup.merchantcenter.client.dto.MerchantProfileDTO;
import io.github.loadup.merchantcenter.client.error.CustomerResultCodeEnum;
import io.github.loadup.merchantcenter.client.http.CustomerHttpService;
import io.github.loadup.productcenter.app.security.ProductActor;
import io.github.loadup.productcenter.client.error.ProductResultCodeEnum;
import io.github.loadup.productcenter.infrastructure.converter.AdmissionEligibilityConverter;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class CustomerEligibilityHttpLookupTest {
    private static final String TOKEN = "synthetic-customer-token";
    private final CustomerHttpService http = mock(CustomerHttpService.class);
    private final HttpTemplate template = mock(HttpTemplate.class);
    private final ProductActor actor = new ProductActor("MERCHANT_APP", "app", "merchant", TOKEN, Set.of());
    private final CustomerEligibilityHttpLookup lookup =
            new CustomerEligibilityHttpLookup(http, () -> actor, remoteContracts(), template);

    @BeforeEach
    void setup() {
        doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get())
                .when(template)
                .withDeadline(any(), any());
    }

    @AfterEach
    void clearTransaction() {
        TransactionSynchronizationManager.clear();
    }

    private static AdmissionEligibilityConverter remoteContracts() {
        var reference = new AtomicReference<AdmissionEligibilityConverter>();
        new ApplicationContextRunner()
                .withInitializer(context -> ((BeanDefinitionRegistry) context.getBeanFactory())
                        .registerBeanDefinition(
                                "remoteContractConverter", new RootBeanDefinition(remoteContractConverterType())))
                .run(context -> reference.set(context.getBean(AdmissionEligibilityConverter.class)));
        return reference.get();
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends AdmissionEligibilityConverter> remoteContractConverterType() {
        try {
            return (Class<? extends AdmissionEligibilityConverter>)
                    Class.forName(AdmissionEligibilityConverter.class.getName() + "Impl");
        } catch (ClassNotFoundException missingGeneratedMapper) {
            throw new IllegalStateException(
                    "Generated AdmissionEligibilityConverter implementation is unavailable", missingGeneratedMapper);
        }
    }

    private MerchantEligibilityDTO allowed(String payee) {
        return new MerchantEligibilityDTO(
                true,
                "ALLOWED",
                new MerchantProfileDTO(payee, "M001", "ENTERPRISE", "RETAIL", "CN", null, null, true),
                1,
                "grant",
                1L);
    }

    private void respond(MerchantEligibilityDTO value) {
        if (value == null) {
            when(http.authorize(anyString(), any())).thenReturn(null);
            return;
        }
        when(http.authorize(anyString(), any())).thenReturn(ServiceResult.success(value));
    }

    @Test
    void delegatesTokenPerRequestAndAcceptsOnlyFactsForTheExpectedPayee() {
        respond(allowed("merchant"));
        var eligibility = lookup.authorizeNewOrder("merchant");
        assertTrue(eligibility.decision().eligible());
        assertEquals("merchant", eligibility.decision().payeeMerchantId());
        assertEquals(1, eligibility.decision().merchantVersion());
        assertEquals(1, eligibility.decision().authorizationVersion());
        assertEquals(
                Map.of(
                        "merchant.id",
                        "merchant",
                        "merchant.code",
                        "M001",
                        "merchant.type",
                        "ENTERPRISE",
                        "merchant.industry",
                        "RETAIL",
                        "merchant.country",
                        "CN",
                        "merchant.active",
                        "true"),
                eligibility.merchantFacts());
        assertThrows(
                UnsupportedOperationException.class,
                () -> eligibility.merchantFacts().put("merchant.id", "other"));
        verify(http)
                .authorize(
                        eq("Bearer " + TOKEN),
                        argThat(command -> command.payeeMerchantId().equals("merchant")
                                && command.action().name().equals("CREATE_ORDER")));
        verify(template).withDeadline(eq(Duration.ofSeconds(4)), any());
        assertThrows(CommonException.class, () -> lookup.authorizeNewOrder("another-merchant"));
    }

    @Test
    void missingAudienceAndActiveTransactionsPreventNetworkAccess() {
        var missingAudience = new CustomerEligibilityHttpLookup(
                http,
                () -> new ProductActor("MERCHANT_APP", "app", "merchant", null, Set.of()),
                remoteContracts(),
                template);
        assertThrows(CommonException.class, () -> missingAudience.authorizeNewOrder("merchant"));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThrows(CommonException.class, () -> lookup.authorizeNewOrder("merchant"));
        verifyNoInteractions(http, template);
    }

    @Test
    void deadlineFailureIsADependencyFailureRatherThanAnUnboundedCall() {
        doThrow(new HttpCallException(HttpCallException.Kind.TIMEOUT))
                .when(template)
                .withDeadline(any(), any());
        var error = assertThrows(HttpCallException.class, () -> lookup.authorizeNewOrder("merchant"));
        assertSame(HttpCallException.Kind.TIMEOUT, error.getKind());
        verifyNoInteractions(http);
    }

    @Test
    void onlyWhitelistedNotFoundBecomesABusinessDenial() {
        when(http.authorize(anyString(), any())).thenReturn(ServiceResult.failure(CustomerResultCodeEnum.NOT_FOUND));
        assertEquals(
                CustomerResultCodeEnum.NOT_FOUND.getCode(),
                lookup.authorizeNewOrder("merchant").decision().reasonCode());
        when(http.authorize(anyString(), any()))
                .thenReturn(ServiceResult.failure(CustomerResultCodeEnum.ACTION_FORBIDDEN));
        var error = assertThrows(CommonException.class, () -> lookup.authorizeNewOrder("merchant"));
        assertSame(ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE, error.getResultCode());
        assertInstanceOf(RemoteBusinessException.class, error.getCause());
        respond(new MerchantEligibilityDTO(
                false, CustomerResultCodeEnum.MERCHANT_INACTIVE.getCode(), null, 0, null, null));
        var denied = lookup.authorizeNewOrder("merchant");
        assertFalse(denied.decision().eligible());
        assertEquals(0, denied.decision().authorizationVersion());
        assertTrue(denied.merchantFacts().isEmpty());
    }

    @Test
    void preservesOptionalLocationFactsWithoutPrematurePolicyValidation() {
        var merchant =
                new MerchantProfileDTO("merchant", "M001", "ENTERPRISE", "RETAIL", "CN", "", "x".repeat(1025), true);
        respond(new MerchantEligibilityDTO(true, "ALLOWED", merchant, 2, "grant", 3L));
        var evidence = lookup.authorizeNewOrder("merchant");
        assertEquals("", evidence.merchantFacts().get("merchant.province"));
        assertEquals("x".repeat(1025), evidence.merchantFacts().get("merchant.city"));
        assertEquals(2, evidence.decision().merchantVersion());
        assertEquals(3, evidence.decision().authorizationVersion());
    }

    @Test
    void malformedRepliesAndTransportFailuresStayDependencyFailures() {
        respond(null);
        var malformed = assertThrows(HttpCallException.class, () -> lookup.authorizeNewOrder("merchant"));
        assertSame(HttpCallException.Kind.RESPONSE_DECODING, malformed.getKind());
        respond(new MerchantEligibilityDTO(true, "ALLOWED", allowed("merchant").merchant(), 0, "grant", 1L));
        var invalid = assertThrows(CommonException.class, () -> lookup.authorizeNewOrder("merchant"));
        assertSame(ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE, invalid.getResultCode());
        var failure = new IllegalStateException("sensitive remote detail");
        when(http.authorize(anyString(), any())).thenThrow(failure);
        var error = assertThrows(CommonException.class, () -> lookup.authorizeNewOrder("merchant"));
        assertSame(ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE, error.getResultCode());
        assertSame(failure, error.getCause());
        assertFalse(error.toString().contains("sensitive remote detail"));
    }
}
