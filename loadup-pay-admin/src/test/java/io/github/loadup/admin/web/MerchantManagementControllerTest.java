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
package io.github.loadup.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.merchantcenter.client.dto.MerchantDTO;
import io.github.loadup.merchantcenter.client.http.MerchantManagementHttpService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

class MerchantManagementControllerTest {
    private final MerchantManagementHttpService center = mock(MerchantManagementHttpService.class);
    private final MerchantManagementController controller =
            new MerchantManagementController(center, new ManagementResponses());

    @Test
    void buildsStaticCodeEntryFromValidatedHttpsOrigin() {
        var merchant = mock(MerchantDTO.class);
        when(merchant.id()).thenReturn("M/1001 中");
        var query = IdQuery.of("merchant-row-1");
        when(center.detail(query)).thenReturn(ServiceResult.success(merchant));

        var result = controller.collectionUrl(query, "https://cashier.k8s.orb.local:8443");

        assertThat(result.data()).isEqualTo("https://cashier.k8s.orb.local:8443/collect?merchantId=M%2F1001+%E4%B8%AD");
        verify(center).detail(query);
    }

    @Test
    void rejectsUnsafeCashierOriginsBeforeLoadingMerchant() {
        for (String origin : List.of(
                "",
                "http://cashier.k8s.orb.local",
                "https://cashier.k8s.orb.local/collect",
                "https://cashier.k8s.orb.local?merchantId=M1",
                "https://cashier.k8s.orb.local#fragment",
                "https://user:pass@cashier.k8s.orb.local",
                "https://cashier.k8s.orb.local:0",
                "https://cashier.k8s.orb.local:70000",
                "https://example.com",
                "https://checkout.example.com",
                "https://cashier.k8s.orb.local ")) {
            assertThatThrownBy(() -> controller.collectionUrl(IdQuery.of("merchant-row-1"), origin))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Public cashier origin unavailable");
        }
        assertThatThrownBy(() -> controller.collectionUrl(IdQuery.of("merchant-row-1"), null))
                .isInstanceOf(IllegalStateException.class);

        verify(center, never()).detail(ArgumentMatchers.any());
    }
}
