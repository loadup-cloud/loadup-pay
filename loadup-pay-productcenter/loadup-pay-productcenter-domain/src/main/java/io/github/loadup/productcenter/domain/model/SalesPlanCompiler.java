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
import io.github.loadup.productcenter.client.error.ContractResultCodeEnum;
import io.github.loadup.productcenter.domain.policy.CommercialPolicyParser;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Compiles exactly one immutable product version per sales plan. */
public final class SalesPlanCompiler {
    public SalesPlanVersion single(
            String code,
            int version,
            ProductVersion product,
            Map<String, TypedValue> values,
            Map<String, OverridePolicy> policies,
            Condition eligibility,
            Condition usage,
            Instant start,
            Instant end,
            int maxChannels) {
        new ConditionEvaluator().validateConfigurationReferences(eligibility, Set.of());
        ContractChecks.interval(start, end);
        var resolver = new ConfigurationResolver();
        var resolved = resolver.apply(
                product,
                resolver.defaults(product),
                values,
                new ValueOrigin(ConfigurationLayer.SALES_PLAN, code, version),
                Map.of());
        policies.forEach((key, policy) -> {
            var field = product.parameters().get(key);
            if (field == null) {
                throw new CommonException(ContractResultCodeEnum.UNKNOWN_PERMISSION_FIELD);
            }
            policy.validateDefinition(field);
            var defaultValue = resolved.values().get(key);
            if (defaultValue != null) {
                policy.validate(field, defaultValue);
            }
        });
        for (var field : product.parameters().values()) {
            if (field.required() && !resolved.values().containsKey(field.key()) && !policies.containsKey(field.key())) {
                throw new CommonException(ContractResultCodeEnum.REQUIRED_FIELD_CANNOT_BE_FILLED);
            }
        }
        if (resolved.values().containsKey("trade.amountModel")) {
            new CommercialPolicyParser().parse(resolved);
        }
        var rule = new Condition.All(List.of(product.usageCondition(), usage));
        new ConditionEvaluator()
                .validateConfigurationReferences(rule, product.parameters().keySet());
        var item = new SalesPlanVersion.Item(
                product,
                true,
                true,
                resolved,
                policies,
                rule,
                new ValueOrigin(ConfigurationLayer.PRODUCT, product.productCode(), product.version()));
        var compiled =
                new SalesPlanVersion(code, version, Map.of("product", item), eligibility, start, end, maxChannels);
        SelectionValidator.validate(compiled.items(), compiled.defaultSelection());
        return compiled;
    }
}
