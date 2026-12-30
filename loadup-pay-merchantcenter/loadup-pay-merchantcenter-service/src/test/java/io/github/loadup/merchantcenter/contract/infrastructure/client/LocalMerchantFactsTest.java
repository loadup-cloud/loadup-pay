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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.commercial.error.ContractResultCodeEnum;
import io.github.loadup.merchantcenter.client.dto.MerchantProfileDTO;
import io.github.loadup.merchantcenter.client.facade.MerchantQueryFacade;
import java.util.Optional;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class LocalMerchantFactsTest {
    private final MerchantQueryFacade remote = mock(MerchantQueryFacade.class);
    private final LocalMerchantFacts provider = new LocalMerchantFacts(remote);

    @Test
    void onlyReturnsVerifiedFacts() {
        when(remote.find("merchant"))
                .thenReturn(Optional.of(
                        new MerchantProfileDTO("merchant", "M001", "ENTERPRISE", "RETAIL", "CN", null, "", true)));
        var facts = provider.load("merchant");
        assertThat(facts.active()).isTrue();
        assertThat(facts.facts())
                .containsOnlyKeys("merchant.code", "merchant.type", "merchant.industry", "merchant.country");
        verify(remote).find("merchant");
    }

    @Test
    void rejectsMismatchedMerchantAndNeverPromotesInactiveMerchant() {
        when(remote.find(any()))
                .thenReturn(Optional.of(
                        new MerchantProfileDTO("other", "M001", "ENTERPRISE", "RETAIL", "CN", null, null, true)));
        var mismatch = Assertions.assertThrows(CommonException.class, () -> provider.load("merchant"));
        assertThat(mismatch.getResultCode()).isSameAs(ContractResultCodeEnum.MERCHANT_UNVERIFIED);
        when(remote.find(any()))
                .thenReturn(Optional.of(
                        new MerchantProfileDTO("merchant", "M001", "ENTERPRISE", "RETAIL", "CN", null, null, false)));
        assertThat(provider.load("merchant").active()).isFalse();
    }
}
