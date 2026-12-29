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
package io.github.loadup.payment.execution.model;

import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import java.time.OffsetDateTime;

public record UnionpayH5ChannelAction(
        String gateway, @DiagnosticHidden java.util.Map<String, String> fields, OffsetDateTime expiresAt)
        implements ChannelPaymentAction {
    public UnionpayH5ChannelAction {
        DomainViolation.require(
                expiresAt != null
                        && ("https://gateway.95516.com/gateway/api/frontTransReq.do".equals(gateway)
                                || "https://gateway.test.95516.com/gateway/api/frontTransReq.do".equals(gateway))
                        && fields != null
                        && fields.containsKey("signature"),
                DomainViolation.Reason.INVALID_ARGUMENT);
        fields = java.util.Map.copyOf(fields);
    }

    @Override
    public PaymentBrand channel() {
        return PaymentBrand.UNIONPAY;
    }

    @Override
    public PaymentMethod method() {
        return PaymentMethod.H5;
    }

    @Override
    public String toString() {
        return "UnionpayH5ChannelAction[redacted]";
    }
}
