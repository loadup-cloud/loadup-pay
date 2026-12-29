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
package io.github.loadup.payment.app.service;

import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Freeze ACP txnTime with the order number before the first network attempt. */
final class ChannelOrderNumber {
    private static final DateTimeFormatter ACP =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneId.of("Asia/Shanghai"));

    private ChannelOrderNumber() {}

    static String payment(PaymentBrand brand, Clock clock, PaymentMethod method, String entropy) {
        return freeze(brand, clock, method == PaymentMethod.H5 ? 'H' : 'Q', entropy);
    }

    static String refund(PaymentBrand brand, Clock clock, String entropy) {
        return freeze(brand, clock, 'R', entropy);
    }

    private static String freeze(PaymentBrand brand, Clock clock, char product, String entropy) {
        return brand == PaymentBrand.UNIONPAY ? ACP.format(clock.instant()) + product + entropy.substring(15) : entropy;
    }
}
