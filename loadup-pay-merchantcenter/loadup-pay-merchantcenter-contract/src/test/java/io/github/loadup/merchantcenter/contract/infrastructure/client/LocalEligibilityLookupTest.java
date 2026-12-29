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
package io.github.loadup.merchantcenter.contract.infrastructure.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.merchantcenter.client.dto.MerchantEligibilityDTO;
import io.github.loadup.merchantcenter.client.dto.MerchantProfileDTO;
import io.github.loadup.merchantcenter.client.facade.MerchantEligibilityFacade;
import io.github.loadup.merchantcenter.contract.infrastructure.converter.AdmissionEligibilityConverter;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class LocalEligibilityLookupTest {
    private final MerchantEligibilityFacade merchants = mock(MerchantEligibilityFacade.class);
    private final LocalEligibilityLookup lookup = new LocalEligibilityLookup(merchants, remoteContracts());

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

    @Test
    void onlyAcceptsFactsForTheExpectedPayee() {
        when(merchants.authorize(any())).thenReturn(allowed("merchant"));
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
        when(merchants.authorize(any())).thenReturn(allowed("other"));
        assertThrows(CommonException.class, () -> lookup.authorizeNewOrder("merchant"));
    }
}
