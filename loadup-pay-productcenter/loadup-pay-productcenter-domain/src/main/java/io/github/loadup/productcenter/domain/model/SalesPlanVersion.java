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
package io.github.loadup.productcenter.domain.model;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.productcenter.client.error.ContractResultCodeEnum;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Published immutable sales plan version with compiled items. */
public record SalesPlanVersion(
        String planCode,
        int version,
        Map<String, Item> items,
        Condition eligibilityCondition,
        Instant saleStartsAt,
        Instant saleEndsAt,
        int maxChannels) {
    public SalesPlanVersion {
        planCode = ContractChecks.code(planCode);
        version = ContractChecks.version(version);
        ContractChecks.interval(saleStartsAt, saleEndsAt);
        items = Map.copyOf(items);
        if (!items.keySet().equals(Set.of("product"))) {
            throw new CommonException(ContractResultCodeEnum.INVALID_CATALOG_DEFINITION);
        }
        int available = channels(items.get("product").configuration());
        if (available == 0 && maxChannels != 0 || available > 0 && (maxChannels < 1 || maxChannels > available)) {
            throw new CommonException(ContractResultCodeEnum.INVALID_CATALOG_DEFINITION);
        }
    }

    private static int channels(ResolvedConfiguration configuration) {
        return (int) configuration.values().entrySet().stream()
                .filter(e -> e.getKey().startsWith("channel.") && e.getKey().endsWith(".enabled"))
                .filter(e -> TypedValue.bool(true).equals(e.getValue()))
                .map(e -> e.getKey().split("[.]")[1])
                .distinct()
                .count();
    }

    public void validateSelection(ResolvedConfiguration configuration) {
        int selected = channels(configuration);
        if (selected > maxChannels || maxChannels > 0 && selected == 0) {
            throw new CommonException(ContractResultCodeEnum.VALUE_NOT_ALLOWED);
        }
    }

    public boolean canSellAt(Instant time) {
        return !time.isBefore(saleStartsAt) && (saleEndsAt == null || time.isBefore(saleEndsAt));
    }

    public Set<String> defaultSelection() {
        return items.entrySet().stream()
                .filter(e -> e.getValue().defaultSelected())
                .map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }

    public record Item(
            ProductVersion product,
            boolean required,
            boolean defaultSelected,
            ResolvedConfiguration configuration,
            Map<String, OverridePolicy> merchantPolicies,
            Condition usageCondition,
            ValueOrigin productOrigin) {
        public Item {
            merchantPolicies = Map.copyOf(merchantPolicies);
        }
    }
}
