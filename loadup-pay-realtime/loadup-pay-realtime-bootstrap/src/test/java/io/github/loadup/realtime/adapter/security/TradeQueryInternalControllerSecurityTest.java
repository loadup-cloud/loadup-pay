/*
 * Copyright (C) 2026 LoadUp Cloud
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
package io.github.loadup.realtime.adapter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.realtime.adapter.web.TradeQueryInternalController;
import io.github.loadup.realtime.client.dto.TradeDetailDTO;
import io.github.loadup.realtime.client.facade.MerchantTradeQueryFacade;
import io.github.loadup.realtime.client.query.TradeDetailQuery;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class TradeQueryInternalControllerSecurityTest {
    private AnnotationConfigApplicationContext context;
    private MerchantTradeQueryFacade facade;
    private TradeQueryInternalController controller;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        context = new AnnotationConfigApplicationContext(Support.class);
        facade = context.getBean(MerchantTradeQueryFacade.class);
        controller = context.getBean(TradeQueryInternalController.class);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    @Test
    void authorizedServiceReadsInternalTrades() {
        authenticate("SERVICE", "admin", "pay:realtime:trade:read");
        var query = new TradeDetailQuery(null, "order");
        var detail = mock(TradeDetailDTO.class);
        when(facade.detail(query)).thenReturn(detail);

        assertThat(controller.detail(query).data()).isSameAs(detail);

        verify(facade).detail(query);
    }

    @Test
    void missingAuthenticationCannotReachFacade() {
        assertThatThrownBy(() -> controller.detail(new TradeDetailQuery(null, "order")))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(facade);
    }

    @Test
    void missingAuthorityCannotReachFacade() {
        authenticate("SERVICE", "admin", "unrelated");
        assertThatThrownBy(() -> controller.detail(new TradeDetailQuery(null, "order")))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(facade);
    }

    @Test
    void merchantPrincipalCannotReachInternalTrades() {
        authenticate("MERCHANT", "admin", "pay:realtime:trade:read");
        assertThatThrownBy(() -> controller.detail(new TradeDetailQuery(null, "order")))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(facade);
    }

    @Test
    void merchantAppPrincipalCannotReachInternalTrades() {
        authenticate("MERCHANT_APP", "admin", "pay:realtime:trade:read");
        assertThatThrownBy(() -> controller.detail(new TradeDetailQuery(null, "order")))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(facade);
    }

    private static void authenticate(String type, String service, String authority) {
        var jwt = Jwt.withTokenValue("verified")
                .header("alg", "RS256")
                .subject(service)
                .claim("service_id", service)
                .claim("principal_type", type)
                .build();
        SecurityContextHolder.getContext()
                .setAuthentication(new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(authority))));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class Support {
        @Bean
        MerchantTradeQueryFacade facade() {
            return mock(MerchantTradeQueryFacade.class);
        }

        @Bean
        TradeQueryInternalController controller(MerchantTradeQueryFacade facade) {
            return new TradeQueryInternalController(facade);
        }
    }
}
