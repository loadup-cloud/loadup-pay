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
package io.github.loadup.merchantcenter.app.security;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.merchantcenter.client.enums.PrincipalType;
import java.util.Objects;

/** Identity facts established by the transport's verified credentials. */
public record CustomerActor(PrincipalType principalType, String principalId, String merchantId, boolean canManage) {
    public CustomerActor {
        DomainChecks.text(principalId, 128);
        if (canManage) {
            if (principalType != null || merchantId != null) {
                throw new IllegalArgumentException("Management identity cannot carry merchant identity");
            }
        } else {
            Objects.requireNonNull(principalType);
            DomainChecks.id(merchantId);
        }
    }

    public static CustomerActor management(String serviceId) {
        return new CustomerActor(null, serviceId, null, true);
    }

    public String principalKind() {
        return canManage ? "SERVICE" : principalType.name();
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
