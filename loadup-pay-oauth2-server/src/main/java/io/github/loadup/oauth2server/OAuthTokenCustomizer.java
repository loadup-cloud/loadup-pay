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
package io.github.loadup.oauth2server;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.oauth.OAuthClientSettings;
import io.github.loadup.components.oauth.client.OAuthClientTokenValidator;
import java.util.List;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

/** Adds Pay service identity claims to issued OAuth2 access tokens. */
final class OAuthTokenCustomizer implements OAuth2TokenCustomizer<JwtEncodingContext> {
    private final OAuthClientTokenValidator clients;
    private final PayOAuthClientPolicy policy;

    OAuthTokenCustomizer(OAuthClientTokenValidator clients, PayOAuthClientPolicy policy) {
        this.clients = clients;
        this.policy = policy;
    }

    @Override
    public void customize(JwtEncodingContext context) {
        if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())
                || !AuthorizationGrantType.CLIENT_CREDENTIALS.equals(context.getAuthorizationGrantType())) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT);
        }
        var client = clients.requireAuthorizedClient(context);
        // Business policy is also checked at issuance in case records were imported administratively.
        try {
            policy.validate(client);
        } catch (CommonException invalid) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT);
        }
        String service = client.getClientSettings().getSetting(PayOAuthClientSettings.SERVICE);
        String audience = client.getClientSettings().getSetting(OAuthClientSettings.AUDIENCE);
        String principalType = client.getClientSettings().getSetting(PayOAuthClientSettings.PRINCIPAL_TYPE);
        String merchantId = client.getClientSettings().getSetting(PayOAuthClientSettings.MERCHANT);
        if (principalType == null || principalType.isBlank()) {
            principalType = PayOAuthClientSettings.SERVICE_TYPE;
        }
        if (service == null || service.isBlank() || audience == null || audience.isBlank()) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT);
        }
        var scopes = context.getAuthorizedScopes();
        // Only merchant order credentials may travel through this fixed admission chain.
        boolean orderAdmission = "acquire".equals(audience)
                && (PayOAuthClientSettings.MERCHANT_APP.equals(principalType)
                        || PayOAuthClientSettings.MERCHANT_TYPE.equals(principalType))
                && scopes.contains("pay:product:admit")
                && (scopes.contains("pay:acquire:create")
                        || scopes.contains("pay:acquire:checkout")
                        || scopes.contains("pay:acquire:static"));
        var claims = context.getClaims();
        claims.audience(orderAdmission ? List.of("acquire", "productcenter", "merchantcenter") : List.of(audience))
                .claim("principal_type", principalType)
                .claim("token_use", "access")
                .claim("permissions", scopes.stream().sorted().toList());
        if (PayOAuthClientSettings.SERVICE_TYPE.equals(principalType)) {
            claims.subject(service).claim("service_id", service);
        } else if (PayOAuthClientSettings.MERCHANT_APP.equals(principalType)) {
            if (merchantId == null || merchantId.isBlank()) {
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT);
            }
            claims.subject(service).claim("service_id", service).claim("merchant_id", merchantId);
        } else if (PayOAuthClientSettings.MERCHANT_TYPE.equals(principalType)) {
            if (merchantId == null || merchantId.isBlank()) {
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT);
            }
            claims.subject(merchantId).claim("merchant_id", merchantId);
        } else {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT);
        }
    }
}
