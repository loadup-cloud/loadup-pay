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
package io.github.loadup.contracts.commercial.plan;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.commercial.error.ContractResultCodeEnum;
import java.util.HashMap;
import java.util.Map;

public final class ContractValues {
    private ContractValues() {}

    public static Map<String, TypedValue> typedValues(ProductVersion product, Map<String, String> input) {
        Map<String, TypedValue> result = new HashMap<>();
        if (input == null) {
            return Map.of();
        }
        input.forEach((field, value) -> {
            ParameterDefinition parameter = product.parameters().get(field);
            if (parameter == null || value == null) {
                throw new CommonException(ContractResultCodeEnum.UNKNOWN_OR_NULL_PARAMETER);
            }
            result.put(field, new TypedValue(parameter.type(), value));
        });
        return Map.copyOf(result);
    }
}
