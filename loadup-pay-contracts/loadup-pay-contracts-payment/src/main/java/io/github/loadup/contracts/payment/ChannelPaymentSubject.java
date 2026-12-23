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

import io.github.loadup.commons.error.DomainViolation;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;

/** Derive once at allocation. All later stages validate the frozen value without rewriting it. */
public final class ChannelPaymentSubject {
    private static final int WECHAT_BYTES = 127;

    private ChannelPaymentSubject() {}

    public static boolean validOriginal(String value) {
        return value != null && !value.isBlank() && value.length() <= 200 && validText(value);
    }

    private static boolean validText(String value) {
        return value.chars().noneMatch(Character::isISOControl)
                && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }

    public static String derive(String original, PaymentChoiceDTO choice) {
        DomainViolation.require(validOriginal(original), DomainViolation.Reason.INVALID_ARGUMENT);
        String result = switch (choice.channel()) {
            case ALIPAY -> original.replace('/', '／').replace('=', '＝').replace('&', '＆');
            case WECHAT -> wechat(original, choice.method());
            case UNIONPAY -> original;
        };
        DomainViolation.require(
                accepts(choice.channel(), choice.method(), result), DomainViolation.Reason.INVALID_ARGUMENT);
        return result;
    }

    private static boolean unsupportedCodePaymentCharacter(int cp) {
        return cp > 0xFFFD;
    }

    private static String wechat(String value, PaymentMethod method) {
        if (method == PaymentMethod.PAYMENT_CODE) {
            // Match the V2 XML codec, which also excludes U+FFFE and U+FFFF.
            var text = new StringBuilder(value.length());
            value.codePoints().forEach(cp -> text.appendCodePoint(unsupportedCodePaymentCharacter(cp) ? '？' : cp));
            value = text.toString();
        }
        if (value.getBytes(StandardCharsets.UTF_8).length <= WECHAT_BYTES) {
            return value;
        }
        // Do not let leading whitespace consume the entire budget. On overflow the encoder
        // leaves the first incomplete code point unread, including both halves of a surrogate pair.
        var input = CharBuffer.wrap(value.stripLeading());
        var bytes = ByteBuffer.allocate(WECHAT_BYTES);
        StandardCharsets.UTF_8.newEncoder().encode(input, bytes, true);
        return StandardCharsets.UTF_8.decode(bytes.flip()).toString();
    }

    public static boolean accepts(PaymentBrand brand, PaymentMethod method, String value) {
        if (value == null || value.isBlank() || value.length() > 256 || !validText(value)) {
            return false;
        }
        return switch (brand) {
            case ALIPAY -> value.chars().noneMatch(c -> c == '/' || c == '=' || c == '&');
            case WECHAT ->
                value.getBytes(StandardCharsets.UTF_8).length <= WECHAT_BYTES
                        && (method != PaymentMethod.PAYMENT_CODE
                                || value.codePoints()
                                        .noneMatch(ChannelPaymentSubject::unsupportedCodePaymentCharacter));
            case UNIONPAY -> true;
        };
    }
}
