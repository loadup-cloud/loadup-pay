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
package io.github.loadup.merchantcenter.contract.domain.model;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.commercial.error.ContractResultCodeEnum;
import io.github.loadup.contracts.commercial.plan.ConditionEvaluator;
import io.github.loadup.contracts.commercial.plan.ConfigurationLayer;
import io.github.loadup.contracts.commercial.plan.ConfigurationResolver;
import io.github.loadup.contracts.commercial.plan.MatchResult;
import io.github.loadup.contracts.commercial.plan.ResolvedConfiguration;
import io.github.loadup.contracts.commercial.plan.SalesPlanVersion;
import io.github.loadup.contracts.commercial.plan.SelectionValidator;
import io.github.loadup.contracts.commercial.plan.TypedValue;
import io.github.loadup.contracts.commercial.plan.ValueOrigin;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Signs a sales plan into an immutable merchant contract revision. */
public final class ContractSigner {
    public MerchantContractRevision sign(
            String merchantId,
            String productId,
            String contractId,
            int revision,
            SalesPlanVersion plan,
            Set<String> selectedItems,
            Map<String, Map<String, TypedValue>> merchantValues,
            Map<String, TypedValue> trustedMerchantFacts,
            Instant signedAt,
            Instant effectiveFrom,
            Instant effectiveTo) {
        if (!plan.canSellAt(signedAt)) {
            throw new CommonException(ContractResultCodeEnum.PLAN_OUTSIDE_SALE_WINDOW);
        }
        if (new ConditionEvaluator().evaluate(plan.eligibilityCondition(), trustedMerchantFacts, Map.of())
                != MatchResult.MATCH) {
            throw new CommonException(ContractResultCodeEnum.MERCHANT_ELIGIBILITY_NOT_ESTABLISHED);
        }
        Set<String> selected = Set.copyOf(selectedItems);
        SelectionValidator.validate(plan.items(), selected);
        if (!selected.containsAll(merchantValues.keySet())) {
            throw new CommonException(ContractResultCodeEnum.OVERRIDE_FOR_UNSELECTED_PRODUCT);
        }
        var resolvedItems = new HashMap<String, ResolvedContractItem>();
        var resolver = new ConfigurationResolver();
        var origin = new ValueOrigin(ConfigurationLayer.MERCHANT, contractId, revision);
        for (String key : selected) {
            var item = plan.items().get(key);
            var configuration = resolver.apply(
                    item.product(),
                    item.configuration(),
                    merchantValues.getOrDefault(key, Map.of()),
                    origin,
                    item.merchantPolicies());
            resolver.validateComplete(item.product(), configuration);
            plan.validateSelection(configuration);
            if (TypedValue.bool(false).equals(configuration.values().get("refund.enabled"))) {
                var values = new HashMap<>(configuration.values());
                var origins = new HashMap<>(configuration.origins());
                for (String field : Set.of("refund.partialAllowed", "refund.windowSeconds")) {
                    if (merchantValues.getOrDefault(key, Map.of()).containsKey(field)) {
                        throw new CommonException(ContractResultCodeEnum.OVERRIDE_FORBIDDEN);
                    }
                    values.remove(field);
                    origins.remove(field);
                }
                configuration = new ResolvedConfiguration(values, origins);
            }
            resolvedItems.put(
                    key,
                    new ResolvedContractItem(
                            item.product().productCode(),
                            item.product().version(),
                            item.product().capabilityCode(),
                            configuration,
                            item.usageCondition(),
                            item.productOrigin()));
        }
        return new MerchantContractRevision(
                merchantId,
                productId,
                contractId,
                revision,
                plan.planCode(),
                plan.version(),
                signedAt,
                effectiveFrom,
                effectiveTo,
                resolvedItems);
    }
}
