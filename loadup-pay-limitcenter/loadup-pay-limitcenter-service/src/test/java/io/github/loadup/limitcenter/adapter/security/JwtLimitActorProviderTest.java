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
package io.github.loadup.limitcenter.adapter.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.resourceserver.LoadUpJwtAuthenticationConverter;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

class JwtLimitActorProviderTest {
    final JwtLimitActorProvider provider = new JwtLimitActorProvider();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void authenticated(String type, String service) {
        var jwt = Jwt.withTokenValue("synthetic")
                .header("alg", "RS256")
                .subject("payment")
                .claim("principal_type", type)
                .claim("service_id", service)
                .build();
        SecurityContextHolder.getContext()
                .setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                        "verified", jwt, List.of(new SimpleGrantedAuthority("pay:limit:reserve"))));
    }

    @Test
    void verifiedServiceClaimsProvideTheTenantAndExactPermissions() {
        authenticated("SERVICE", "payment");
        assertEquals("payment", provider.current().serviceId());
        assertTrue(provider.current().permissions().contains("pay:limit:reserve"));
    }

    @Test
    void aMerchantCannotPromoteItselfIntoTheServiceProtocol() {
        authenticated("MERCHANT_APP", "payment");
        assertThrows(CommonException.class, provider::current);
    }

    @Test
    void serviceBindingAndWhitespaceAreRejected() {
        authenticated("SERVICE", "product");
        assertThrows(CommonException.class, provider::current);
        authenticated("SERVICE", "payment ");
        assertThrows(CommonException.class, provider::current);
    }

    @Test
    void authenticationWithoutVerifiedJwtCredentialsIsRejected() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated("payment", "raw-header", List.of()));
        assertThrows(CommonException.class, provider::current);
    }

    private void authenticateThroughFramework(String subject, String service, List<String> permissions, String scope) {
        var builder = Jwt.withTokenValue("synthetic-pay-service-token")
                .header("alg", "RS256")
                .subject(subject)
                .audience(List.of("limitcenter"))
                .claim("service_id", service)
                .claim("principal_type", "SERVICE")
                .claim("token_use", "access");
        if (permissions != null) {
            builder.claim("permissions", permissions);
        }
        if (scope != null) {
            builder.claim("scope", scope);
        }
        SecurityContextHolder.getContext()
                .setAuthentication(new LoadUpJwtAuthenticationConverter().convert(builder.build()));
    }

    @Test
    void frameworkConverterPreservesRefundRestorePermissionForServiceToken() {
        authenticateThroughFramework("acquire", "acquire", List.of("pay:limit:refund:restore"), null);
        var actor = provider.current();
        assertEquals("acquire", actor.serviceId());
        assertEquals(Set.of("pay:limit:refund:restore"), actor.permissions());
    }

    @Test
    void matchingScopeWithoutPermissionsDoesNotGrantRefundRestore() {
        authenticateThroughFramework("acquire", "acquire", null, "pay:limit:refund:restore");
        var actor = provider.current();
        assertEquals("acquire", actor.serviceId());
        assertFalse(actor.permissions().contains("pay:limit:refund:restore"));
    }

    @Test
    void frameworkAuthenticationWithServiceIdSubjectMismatchIsRejected() {
        authenticateThroughFramework("payment", "acquire", List.of("pay:limit:refund:restore"), null);
        assertThrows(CommonException.class, provider::current);
    }
}
