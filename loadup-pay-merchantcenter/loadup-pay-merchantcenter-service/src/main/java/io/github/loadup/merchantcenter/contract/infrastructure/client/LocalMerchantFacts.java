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

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.commercial.error.ContractResultCodeEnum;
import io.github.loadup.merchantcenter.client.contract.dto.ValueDTO;
import io.github.loadup.merchantcenter.client.facade.MerchantQueryFacade;
import io.github.loadup.merchantcenter.contract.app.model.ContractMerchantProfile;
import io.github.loadup.merchantcenter.contract.app.port.MerchantFactsProvider;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class LocalMerchantFacts implements MerchantFactsProvider {
    private final MerchantQueryFacade merchants;

    public LocalMerchantFacts(MerchantQueryFacade merchants) {
        this.merchants = merchants;
    }

    @Override
    public ContractMerchantProfile load(String id) {
        var profile =
                merchants.find(id).orElseThrow(() -> new CommonException(ContractResultCodeEnum.MERCHANT_UNVERIFIED));
        if (!id.equals(profile.id())) {
            throw new CommonException(ContractResultCodeEnum.MERCHANT_UNVERIFIED);
        }
        Map<String, ValueDTO> facts = new HashMap<>();
        put(facts, "merchant.code", profile.merchantCode());
        put(facts, "merchant.type", profile.type());
        put(facts, "merchant.industry", profile.industry());
        put(facts, "merchant.country", profile.country());
        put(facts, "merchant.province", profile.province());
        put(facts, "merchant.city", profile.city());
        return new ContractMerchantProfile(id, profile.active(), Map.copyOf(facts));
    }

    private static void put(Map<String, ValueDTO> facts, String key, String value) {
        if (value != null && !value.isBlank()) {
            facts.put(key, new ValueDTO("STRING", value));
        }
    }
}
