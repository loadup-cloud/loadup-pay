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
package io.github.loadup.cashier.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.loadup.cashier.domain.WalletEnvironment;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RequestCashierCapabilitiesTest {
    private static final PaymentChoiceDTO ALIPAY_H5 = new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5);
    private static final PaymentChoiceDTO ALIPAY_JSAPI = new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.JSAPI);
    private static final PaymentChoiceDTO WECHAT_H5 = new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5);
    private static final PaymentChoiceDTO WECHAT_JSAPI = new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.JSAPI);
    private static final PaymentChoiceDTO UNION_QR = new PaymentChoiceDTO(PaymentBrand.UNIONPAY, PaymentMethod.QR_CODE);
    private static final PaymentChoiceDTO UNION_H5 = new PaymentChoiceDTO(PaymentBrand.UNIONPAY, PaymentMethod.H5);

    private static RequestCashierCapabilities capabilities(String userAgent, boolean wechatTicket) {
        var request = mock(HttpServletRequest.class);
        when(request.getHeader("User-Agent")).thenReturn(userAgent);
        var wechat = mock(WechatCashierIdentity.class);
        when(wechat.available(request)).thenReturn(wechatTicket);
        return new RequestCashierCapabilities(request, wechat);
    }

    @Test
    void walletClientsOnlyAllowTheirOwnImplementedInteraction() {
        assertEquals(Set.of(ALIPAY_H5), capabilities("AlipayClient/10", false).choices());
        assertEquals(Set.of(), capabilities("MicroMessenger/8", false).choices());
        assertEquals(
                Set.of(WECHAT_JSAPI), capabilities("MicroMessenger/8", true).choices());
        assertEquals(Set.of(UNION_H5), capabilities("UnionPay/9", false).choices());
        assertEquals(Set.of(), capabilities("AlipayClient/10 UnionPay/9", false).choices());
    }

    @Test
    void normalBrowsersUseTheNarrowedMobileOrDesktopMatrix() {
        assertEquals(
                Set.of(ALIPAY_H5, WECHAT_H5, UNION_H5),
                capabilities("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0)", false).choices());
        assertEquals(
                Set.of(ALIPAY_H5, UNION_QR),
                capabilities("Mozilla/5.0 (Macintosh; Intel Mac OS X 15_0)", false)
                        .choices());
        assertEquals(
                Set.of(ALIPAY_H5, UNION_QR), capabilities("Unknown/1", false).choices());
        assertEquals(
                Set.of(), capabilities("MicroMessenger/8 AlipayClient/10", true).choices());
    }

    @Test
    void displayAndSubmissionBothRejectForgedAndConflictingMarkers() {
        for (PaymentChoiceDTO choice : List.of(ALIPAY_H5, ALIPAY_JSAPI, WECHAT_H5, WECHAT_JSAPI, UNION_H5)) {
            assertEquals(
                    choice.equals(UNION_H5),
                    WalletEnvironment.supported("UnionPay/9").contains(choice));
            assertFalse(WalletEnvironment.supported("MicroMessenger/8 AlipayClient/10")
                    .contains(choice));
        }
        assertFalse(WalletEnvironment.supported("MicroMessenger/8").contains(ALIPAY_H5));
        assertFalse(WalletEnvironment.supported("MicroMessenger/8").contains(WECHAT_H5));
        assertTrue(WalletEnvironment.supported("MicroMessenger/8").contains(WECHAT_JSAPI));
        assertFalse(WalletEnvironment.supported("AlipayClient/10").contains(ALIPAY_JSAPI));
        assertFalse(WalletEnvironment.supported("AlipayClient/10").contains(WECHAT_JSAPI));
        assertFalse(WalletEnvironment.supported("AlipayClient/10").contains(WECHAT_H5));
        assertTrue(WalletEnvironment.supported("AlipayClient/10").contains(ALIPAY_H5));
        assertTrue(WalletEnvironment.supported("Mobile Safari").contains(WECHAT_H5));
        assertTrue(WalletEnvironment.supported("Mobile Safari").contains(ALIPAY_H5));
        assertFalse(WalletEnvironment.supported("Mobile Safari").contains(WECHAT_JSAPI));
        assertFalse(WalletEnvironment.supported("Mobile Safari").contains(ALIPAY_JSAPI));
        assertFalse(WalletEnvironment.supported("Macintosh Safari").contains(WECHAT_H5));
        assertTrue(WalletEnvironment.supported("Macintosh Safari").contains(ALIPAY_H5));
        assertFalse(WalletEnvironment.supported(null).contains(WECHAT_H5));
    }
}
