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
package io.github.loadup.merchantcenter.contract.app.model;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.contracts.commercial.terms.AcquiringTermsDTO;
import io.github.loadup.productcenter.domain.model.ValueOrigin;
import java.util.Map;

/**
 * Acquiring terms compiled from a commercial policy.
 *
 * @param compilerVersion terms compiler version
 * @param contractId contract id
 * @param revision contract revision
 * @param snapshotHash contract snapshot hash
 * @param terms compiled acquiring terms
 * @param origins provenance of each compiled value
 */
public record CompiledAcquiringTerms(
        int compilerVersion,
        String contractId,
        int revision,
        String snapshotHash,
        AcquiringTermsDTO terms,
        Map<String, ValueOrigin> origins) {
    public CompiledAcquiringTerms {
        origins = Map.copyOf(origins);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
