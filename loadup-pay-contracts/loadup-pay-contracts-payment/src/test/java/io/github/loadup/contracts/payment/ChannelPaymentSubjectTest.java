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
package io.github.loadup.contracts.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.loadup.commons.error.DomainViolation;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChannelPaymentSubjectTest {
    private final PaymentChoiceDTO h5 = new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5);

    @Test
    void preservesCompleteCodePointsAtTheWechatByteBoundary() {
        var exact = "中".repeat(41) + "😀";
        assertEquals(127, exact.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(exact, ChannelPaymentSubject.derive(exact + "!", h5));
        var prefix = "中".repeat(41) + "A";
        assertEquals(prefix, ChannelPaymentSubject.derive(prefix + "😀", h5));
        assertEquals("中".repeat(42), ChannelPaymentSubject.derive("中".repeat(50), h5));
        assertEquals("商品", ChannelPaymentSubject.derive(" ".repeat(150) + "商品", h5));
        assertFalse(ChannelPaymentSubject.accepts(h5.channel(), h5.method(), exact + "!"));
    }

    @Test
    void onlyWechatCodePaymentReplacesSupplementaryCharacters() {
        var code = new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.PAYMENT_CODE);
        assertEquals("商品？", ChannelPaymentSubject.derive("商品😀", code));
        assertEquals("？？", ChannelPaymentSubject.derive("\uFFFE\uFFFF", code));
        assertFalse(ChannelPaymentSubject.accepts(code.channel(), code.method(), "\uFFFE"));
        assertEquals("商品😀", ChannelPaymentSubject.derive("商品😀", h5));
        assertFalse(ChannelPaymentSubject.accepts(code.channel(), code.method(), "商品😀"));
        assertTrue(ChannelPaymentSubject.accepts(code.channel(), code.method(), "商品？"));
    }

    @Test
    void alipayReplacesOnlyProtocolSeparators() {
        var choice = new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.JSAPI);
        String original = "套餐 / A&B=1";
        assertEquals("套餐 ／ A＆B＝1", ChannelPaymentSubject.derive(original, choice));
        assertEquals(original, ChannelPaymentSubject.derive(original, h5));
        assertFalse(ChannelPaymentSubject.accepts(choice.channel(), choice.method(), original));
        assertEquals("／＝＆", ChannelPaymentSubject.derive("/=&", choice));
    }

    @Test
    void rejectsInvalidTextEvenBeyondTheTruncationBoundary() {
        for (var value : List.of(" ", "a\nb", "a".repeat(201), "a".repeat(130) + '\uD800', "\uDC00")) {
            assertFalse(ChannelPaymentSubject.validOriginal(value));
            assertThrows(DomainViolation.class, () -> ChannelPaymentSubject.derive(value, h5));
        }
    }
}
