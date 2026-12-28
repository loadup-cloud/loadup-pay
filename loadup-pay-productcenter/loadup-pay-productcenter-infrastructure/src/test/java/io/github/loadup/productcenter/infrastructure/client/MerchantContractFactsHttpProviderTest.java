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
package io.github.loadup.productcenter.infrastructure.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.merchantcenter.client.dto.MerchantProfileDTO;
import io.github.loadup.merchantcenter.client.error.CustomerResultCodeEnum;
import io.github.loadup.merchantcenter.client.http.MerchantProfileHttpService;
import io.github.loadup.productcenter.client.error.ContractResultCodeEnum;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class MerchantContractFactsHttpProviderTest {
    private final MerchantProfileHttpService remote = mock(MerchantProfileHttpService.class);
    private final MerchantContractFactsHttpProvider provider = new MerchantContractFactsHttpProvider(remote);

    @AfterEach
    void clear() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void onlyReturnsVerifiedFacts() {
        when(remote.profile(new IdQuery("merchant")))
                .thenReturn(ServiceResult.success(
                        new MerchantProfileDTO("merchant", "M001", "ENTERPRISE", "RETAIL", "CN", null, "", true)));
        var facts = provider.load("merchant");
        assertThat(facts.active()).isTrue();
        assertThat(facts.facts())
                .containsOnlyKeys("merchant.code", "merchant.type", "merchant.industry", "merchant.country");
        verify(remote).profile(new IdQuery("merchant"));
    }

    @Test
    void rejectsMismatchedMerchantAndNeverPromotesInactiveMerchant() {
        when(remote.profile(any()))
                .thenReturn(ServiceResult.success(
                        new MerchantProfileDTO("other", "M001", "ENTERPRISE", "RETAIL", "CN", null, null, true)));
        var mismatch = Assertions.assertThrows(CommonException.class, () -> provider.load("merchant"));
        assertThat(mismatch.getResultCode()).isSameAs(ContractResultCodeEnum.MERCHANT_UNVERIFIED);
        when(remote.profile(any()))
                .thenReturn(ServiceResult.success(
                        new MerchantProfileDTO("merchant", "M001", "ENTERPRISE", "RETAIL", "CN", null, null, false)));
        assertThat(provider.load("merchant").active()).isFalse();
    }

    @Test
    void remoteRejectionKeepsCauseAndCallFailuresKeepTheirClassification() {
        when(remote.profile(any())).thenReturn(ServiceResult.failure(CustomerResultCodeEnum.ACTION_FORBIDDEN));
        var rejected = Assertions.assertThrows(CommonException.class, () -> provider.load("merchant"));
        assertThat(rejected.getResultCode()).isSameAs(ContractResultCodeEnum.MERCHANT_PROVIDER_UNAVAILABLE);
        assertThat(rejected.getCause()).isInstanceOf(RemoteBusinessException.class);
        var timeout = new HttpCallException(HttpCallException.Kind.TIMEOUT);
        when(remote.profile(any())).thenThrow(timeout);
        var failed = Assertions.assertThrows(HttpCallException.class, () -> provider.load("merchant"));
        assertThat(failed).isSameAs(timeout);
    }

    @Test
    void neverCallsRemoteInsideTheContractTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThatThrownBy(() -> provider.load("merchant")).isInstanceOf(CommonException.class);
        verifyNoInteractions(remote);
    }
}
