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
import java.util.Map;

/**
 * Resolved configuration values keyed by parameter, with their provenance.
 *
 * @param values resolved values keyed by parameter key
 * @param origins provenance of each resolved value
 */
public record ResolvedConfiguration(Map<String, TypedValue> values, Map<String, ValueOrigin> origins) {
    public ResolvedConfiguration {
        values = ContractChecks.map(values);
        origins = ContractChecks.map(origins);
        if (!values.keySet().equals(origins.keySet())) {
            throw new CommonException(ContractResultCodeEnum.MISSING_VALUE_PROVENANCE);
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
