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
package io.github.loadup.limitcenter.infrastructure.config;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Transport settings for payment evidence lookups.
 *
 * @param serviceId service id used when requesting an access token
 * @param audience audience requested for the access token
 */
public record PaymentEvidenceProperties(
        @NotBlank @Size(max = 64) String serviceId,
        @NotBlank @Size(max = 128) String audience) {
    public PaymentEvidenceProperties {
        DomainChecks.id(serviceId);
        DomainChecks.text(audience, 128);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
