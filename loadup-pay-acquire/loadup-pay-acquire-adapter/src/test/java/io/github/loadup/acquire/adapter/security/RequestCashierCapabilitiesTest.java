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
package io.github.loadup.acquire.adapter.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RequestCashierCapabilitiesTest {
    private static RequestCashierCapabilities request(String... values) {
        var request = mock(HttpServletRequest.class);
        when(request.getHeaders("X-Checkout-Options")).thenReturn(Collections.enumeration(List.of(values)));
        return new RequestCashierCapabilities(request);
    }

    @Test
    void parsesTheExplicitOptionAllowlist() {
        assertEquals(
                Set.of(
                        new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.JSAPI),
                        new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5)),
                request("WECHAT.JSAPI,ALIPAY.H5").choices());
        assertTrue(request("NONE").choices().isEmpty());
        assertTrue(request().choices().isEmpty());
    }

    @Test
    void rejectsUnknownDuplicateWhitespaceOversizedAndDuplicateHeaders() {
        for (String value : List.of(
                "",
                " ",
                "ALIPAY.JSAPI",
                "WECHAT.JSAPI,WECHAT.JSAPI",
                " WECHAT.JSAPI",
                "WECHAT.JSAPI,",
                "WECHAT.H5,WECHAT.H5," + "A".repeat(120))) {
            assertThrows(CommonException.class, () -> request(value).choices(), value);
        }
        assertThrows(
                CommonException.class, () -> request("WECHAT.H5", "ALIPAY.H5").choices());
    }
}
