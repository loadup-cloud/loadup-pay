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
package io.github.loadup.contracts.payment;

import java.net.InetAddress;

/** Validates payer IP literals without DNS lookup. */
public final class PayerClientIp {
    private PayerClientIp() {}

    public static boolean isValid(String value) {
        if (value == null
                || value.isBlank()
                || value.length() > 45
                || value.indexOf('%') >= 0
                || value.indexOf('[') >= 0
                || value.indexOf(']') >= 0) {
            return false;
        }
        try {
            var address = InetAddress.ofLiteral(value);
            return !address.isAnyLocalAddress() && !address.isLoopbackAddress() && !address.isMulticastAddress();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
