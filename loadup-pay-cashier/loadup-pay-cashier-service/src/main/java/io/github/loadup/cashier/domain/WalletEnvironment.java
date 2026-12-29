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
package io.github.loadup.cashier.domain;

import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/** User agent support is an upper bound. Only the order snapshot can grant payment rights. */
public final class WalletEnvironment {
    private WalletEnvironment() {}

    private static final PaymentChoiceDTO UNION_H5 = new PaymentChoiceDTO(PaymentBrand.UNIONPAY, PaymentMethod.H5);
    private static final PaymentChoiceDTO UNION_QR = new PaymentChoiceDTO(PaymentBrand.UNIONPAY, PaymentMethod.QR_CODE);
    private static final PaymentChoiceDTO ALIPAY_H5 = new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5);
    private static final PaymentChoiceDTO WECHAT_H5 = new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5);
    private static final PaymentChoiceDTO WECHAT_JSAPI = new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.JSAPI);

    public static Set<PaymentChoiceDTO> supported(String ua) {
        var wallets = wallets(ua);
        if (wallets.size() > 1) return Set.of();
        if (wallets.contains(PaymentBrand.WECHAT)) {
            return Set.of(WECHAT_JSAPI);
        }
        if (wallets.contains(PaymentBrand.ALIPAY)) return Set.of(ALIPAY_H5);
        if (wallets.contains(PaymentBrand.UNIONPAY)) return Set.of(UNION_H5);
        if (isMobile(ua)) return Set.of(ALIPAY_H5, WECHAT_H5, UNION_H5);
        return Set.of(ALIPAY_H5, UNION_QR);
    }

    private static Set<PaymentBrand> wallets(String userAgent) {
        String ua = userAgent == null ? "" : userAgent.toLowerCase(Locale.ROOT);
        EnumSet<PaymentBrand> found = EnumSet.noneOf(PaymentBrand.class);
        if (ua.contains("micromessenger") || ua.contains("wechat")) found.add(PaymentBrand.WECHAT);
        if (ua.contains("alipayclient")) found.add(PaymentBrand.ALIPAY);
        if (ua.contains("unionpay")
                || ua.contains("cloudpay")
                || ua.contains("cloudquickpass")
                || ua.contains("yinlian")
                || ua.contains("uppay")
                || ua.contains("yunshanfu")) {
            found.add(PaymentBrand.UNIONPAY);
        }
        return found;
    }

    private static boolean isMobile(String userAgent) {
        String ua = userAgent == null ? "" : userAgent.toLowerCase(Locale.ROOT);
        return ua.contains("mobile")
                || ua.contains("android")
                || ua.contains("iphone")
                || ua.contains("ipad")
                || ua.contains("ipod")
                || ua.contains("windows phone")
                || ua.contains("harmonyos");
    }
}
