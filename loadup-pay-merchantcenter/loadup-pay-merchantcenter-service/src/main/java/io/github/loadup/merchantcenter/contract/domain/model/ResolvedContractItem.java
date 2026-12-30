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
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.contracts.commercial.error.ContractResultCodeEnum;
import io.github.loadup.contracts.commercial.plan.Condition;
import io.github.loadup.contracts.commercial.plan.ConditionEvaluator;
import io.github.loadup.contracts.commercial.plan.ConfigurationLayer;
import io.github.loadup.contracts.commercial.plan.ContractChecks;
import io.github.loadup.contracts.commercial.plan.ResolvedConfiguration;
import io.github.loadup.contracts.commercial.plan.ValueOrigin;
import java.util.Objects;

/**
 * Contract item resolved to a product version and configuration.
 *
 * @param productCode product code
 * @param productVersion product version
 * @param capabilityCode capability the item provides
 * @param configuration resolved item configuration
 * @param usageCondition condition that gates item usage
 * @param productOrigin source product version
 */
public record ResolvedContractItem(
        String productCode,
        int productVersion,
        String capabilityCode,
        ResolvedConfiguration configuration,
        Condition usageCondition,
        ValueOrigin productOrigin) {
    public ResolvedContractItem {
        productCode = ContractChecks.code(productCode);
        productVersion = ContractChecks.version(productVersion);
        capabilityCode = ContractChecks.code(capabilityCode);
        Objects.requireNonNull(productOrigin, "product origin");
        if (productOrigin.layer() != ConfigurationLayer.PRODUCT) {
            throw new CommonException(ContractResultCodeEnum.INVALID_PRODUCT_ORIGIN);
        }
        Objects.requireNonNull(configuration, "configuration");
        new ConditionEvaluator().validate(usageCondition);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
