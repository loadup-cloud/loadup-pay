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
package io.github.loadup.acquire.adapter.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.acquire.app.security.CashierActor;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.ChannelIdentityInteractionDTO;
import io.github.loadup.contracts.payment.H5SceneInteractionDTO;
import io.github.loadup.contracts.payment.H5SceneType;
import io.github.loadup.contracts.payment.PayerIdentityType;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class RequestCashierInteractionProviderTest {
    @Test
    void onlyServerRemoteAddressIsUsedAndJsapiCannotAcceptABrowserSuppliedIdentity() {
        var request = mock(HttpServletRequest.class);
        stubHeader(request, "X-Checkout-IP", "203.0.113.10");
        when(request.getHeaders("X-Checkout-Options")).thenReturn(Collections.enumeration(List.of("WECHAT.H5")));
        var provider = new RequestCashierInteractionProvider(request, new RequestCashierCapabilities(request));
        var actor = new CashierActor("session", "order", LocalDateTime.of(2026, 10, 25, 12, 0));
        var result = (H5SceneInteractionDTO)
                provider.prepare(actor, "merchant-1", new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5));
        assertEquals("203.0.113.10", result.payerClientIp());
        assertEquals(H5SceneType.WAP, result.sceneType());
        assertThrows(
                CommonException.class,
                () -> provider.prepare(
                        actor, "merchant-1", new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.JSAPI)));
        stubHeader(request, "X-Checkout-IP", "127.0.0.1");
        assertThrows(
                CommonException.class,
                () -> provider.prepare(
                        actor, "merchant-1", new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5)));
        verify(request, never()).getHeader("X-Forwarded-For");
        verify(request, never()).getHeaders("X-Forwarded-For");
    }

    @Test
    void rejectsDuplicatedOrMalformedCheckoutHeaders() {
        var request = mock(HttpServletRequest.class);
        when(request.getHeaders("X-Checkout-Options")).thenReturn(Collections.enumeration(List.of("WECHAT.JSAPI")));
        stubHeader(request, "X-Checkout-Payer", "openid-1");
        stubHeader(request, "X-Checkout-App", "wx-app");
        stubHeader(request, "X-Checkout-Merchant", "merchant-1");
        var provider = new RequestCashierInteractionProvider(request, new RequestCashierCapabilities(request));
        var actor = new CashierActor("session", "order", LocalDateTime.of(2026, 10, 25, 12, 0));
        var jsapi = new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.JSAPI);

        when(request.getHeaders("X-Checkout-Payer"))
                .thenReturn(Collections.enumeration(List.of("openid-1", "openid-2")));
        stubHeader(request, "X-Checkout-App", "wx-app");
        assertThrows(CommonException.class, () -> provider.prepare(actor, "merchant-1", jsapi));

        stubHeader(request, "X-Checkout-Payer", "openid-1");
        when(request.getHeaders("X-Checkout-App")).thenReturn(Collections.enumeration(List.of("wx-app", "wx-other")));
        assertThrows(CommonException.class, () -> provider.prepare(actor, "merchant-1", jsapi));

        stubHeader(request, "X-Checkout-App", "wx-app");
        stubHeader(request, "X-Checkout-Payer", "openid\r\nInjected");
        assertThrows(CommonException.class, () -> provider.prepare(actor, "merchant-1", jsapi));

        stubHeader(request, "X-Checkout-Payer", "x".repeat(129));
        assertThrows(CommonException.class, () -> provider.prepare(actor, "merchant-1", jsapi));

        stubHeader(request, "X-Checkout-Payer", "openid-1");
        stubHeader(request, "X-Checkout-Merchant", "merchant-2");
        assertThrows(CommonException.class, () -> provider.prepare(actor, "merchant-1", jsapi));

        when(request.getHeaders("X-Checkout-Merchant")).thenReturn(Collections.emptyEnumeration());
        assertThrows(CommonException.class, () -> provider.prepare(actor, "merchant-1", jsapi));

        stubHeader(request, "X-Checkout-Merchant", "merchant-1");
        when(request.getHeaders("X-Checkout-Merchant"))
                .thenReturn(Collections.enumeration(List.of("merchant-1", "merchant-2")));
        assertThrows(CommonException.class, () -> provider.prepare(actor, "merchant-1", jsapi));

        stubHeader(request, "X-Checkout-Merchant", "merchant-1");

        stubHeader(request, "X-Checkout-IP", "203.0.113.10");
        when(request.getHeaders("X-Checkout-Options")).thenReturn(Collections.enumeration(List.of("WECHAT.H5")));
        when(request.getHeaders("X-Checkout-IP"))
                .thenReturn(Collections.enumeration(List.of("203.0.113.10", "203.0.113.11")));
        assertThrows(
                CommonException.class,
                () -> provider.prepare(
                        actor, "merchant-1", new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5)));
    }

    @Test
    void acceptsJsapiIdentityOnlyForTheOrderMerchant() {
        var request = mock(HttpServletRequest.class);
        when(request.getHeaders("X-Checkout-Options")).thenReturn(Collections.enumeration(List.of("WECHAT.JSAPI")));
        stubHeader(request, "X-Checkout-Payer", "openid-1");
        stubHeader(request, "X-Checkout-App", "wx-app");
        stubHeader(request, "X-Checkout-Merchant", "merchant-1");
        var provider = new RequestCashierInteractionProvider(request, new RequestCashierCapabilities(request));
        var actor = new CashierActor("session", "order", LocalDateTime.of(2026, 10, 25, 12, 0));
        var result = (ChannelIdentityInteractionDTO)
                provider.prepare(actor, "merchant-1", new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.JSAPI));
        assertEquals("openid-1", result.identifier());
        assertEquals("wx-app", result.appScope());
        assertEquals(PayerIdentityType.OPEN_ID, result.identityType());
    }

    private static void stubHeader(HttpServletRequest request, String name, String value) {
        when(request.getHeaders(name)).thenReturn(Collections.enumeration(List.of(value)));
    }
}
