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
package io.github.loadup.merchantcenter.adapter.security;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.merchantcenter.app.security.CustomerActor;
import io.github.loadup.merchantcenter.app.security.CustomerActorProvider;
import io.github.loadup.merchantcenter.client.enums.PrincipalType;
import io.github.loadup.merchantcenter.client.error.CustomerResultCodeEnum;
import java.util.Objects;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/** Resolves the customer actor from the current JWT. */
@Component
public class JwtCustomerActorProvider implements CustomerActorProvider {

    public static final String MANAGE_PERMISSION = "pay:admin:customer:manage";

    private static CommonException denied() {
        return new CommonException(CustomerResultCodeEnum.ACTION_FORBIDDEN);
    }

    @Override
    public CustomerActor current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getCredentials() instanceof Jwt jwt)) {
            throw denied();
        }
        try {
            String type = jwt.getClaimAsString("principal_type");
            String merchant = jwt.getClaimAsString("merchant_id");
            if (type == null || jwt.getSubject() == null) {
                throw denied();
            }
            if ("SERVICE".equals(type)) {
                if (!"admin".equals(jwt.getSubject())
                        || !"admin".equals(jwt.getClaimAsString("service_id"))
                        || authentication.getAuthorities().stream()
                                .noneMatch(authority -> MANAGE_PERMISSION.equals(authority.getAuthority()))) {
                    throw denied();
                }
                return CustomerActor.management(jwt.getSubject());
            }
            PrincipalType principalType = PrincipalType.valueOf(type);
            if (merchant == null || merchant.isBlank()) {
                throw denied();
            }
            if (principalType == PrincipalType.MERCHANT && !Objects.equals(jwt.getSubject(), merchant)) {
                throw denied();
            }
            return new CustomerActor(principalType, jwt.getSubject(), merchant, false);
        } catch (IllegalArgumentException failure) {
            throw denied();
        }
    }
}
