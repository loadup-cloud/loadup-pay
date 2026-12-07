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

import io.github.loadup.commons.json.ToStringAsJson;
import java.util.Objects;

/**
 * Layer and source that produced a resolved configuration value.
 *
 * @param layer configuration layer that supplied the value
 * @param sourceCode code of the supplying source
 * @param sourceVersion version of the supplying source
 */
public record ValueOrigin(ConfigurationLayer layer, String sourceCode, int sourceVersion) {
    public ValueOrigin {
        Objects.requireNonNull(layer, "layer");
        sourceCode = ContractChecks.code(sourceCode);
        sourceVersion = ContractChecks.version(sourceVersion);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
