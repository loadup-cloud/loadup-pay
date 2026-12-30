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
package io.github.loadup.payment.app.security;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import java.util.Set;

/** Created only from a verified service credential by the transport adapter. */
public record PaymentActor(String serviceId, Set<String> permissions) {
    public PaymentActor {
        DomainChecks.id(serviceId);
        permissions = Set.copyOf(permissions);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }

    /** Operation names are supplied by the binding and routing services, never by a caller. */
    public boolean allowsChannelManagement(String managementService, String permission) {
        if ("admin".equals(serviceId) && permission.startsWith("pay:payment:")) {
            return permissions.contains("pay:admin:" + permission.substring("pay:".length()));
        }
        return managementService.equals(serviceId) && permissions.contains(permission);
    }
}
