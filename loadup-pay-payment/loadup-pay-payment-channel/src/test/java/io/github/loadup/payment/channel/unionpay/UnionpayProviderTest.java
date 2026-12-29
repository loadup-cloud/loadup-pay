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
package io.github.loadup.payment.channel.unionpay;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.PaymentCloseReview;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class UnionpayProviderTest {
    @Test
    void canonicalizesDecodedFieldsAndRejectsAmbiguousForms() {
        var fields = AcpClient.parse("z=a%2Bb&signature=abc%3D&a=123".getBytes(UTF_8));
        assertEquals("a=123&z=a+b", AcpClient.canonical(fields));
        for (String bad : new String[] {"a=1&a=2", "a=%", "a=b%26c=d", "a=1&"}) {
            assertThrows(CommonException.class, () -> AcpClient.parse(bad.getBytes(UTF_8)));
        }
    }

    @Test
    void notFoundAfterExpiryRequiresReviewAndNeverReleasesFunds() {
        var client = mock(AcpClient.class);
        var provider = new UnionpayProvider(client, Clock.fixed(Instant.parse("2026-12-29T06:00:00Z"), ZoneOffset.UTC));
        var identity = new ChannelPaymentIdentity(
                "payment",
                "attempt",
                PaymentBrand.UNIONPAY,
                "revision",
                "a".repeat(64),
                "20261229120000H" + "1".repeat(17));
        var target = new ChannelPaymentTarget(
                identity,
                PaymentAmounts.cnyAmount(100, "CNY"),
                OffsetDateTime.parse("2026-12-29T05:00:00Z"),
                PaymentMethod.H5);
        when(client.exchange(any(), any())).thenReturn(Map.of("respCode", "34"));
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN, provider.query(null, target).kind());
        var result = provider.close(null, target, ignored -> {});
        assertEquals(ChannelPaymentOutcome.Kind.UNKNOWN, result.kind());
        assertEquals(
                PaymentCloseReview.UNIONPAY_EXPIRED_NOT_FOUND,
                PaymentCloseReview.from(result).orElseThrow());
    }

    @Test
    void queryRequiresOriginalSuccessAndMatchingAmountAndMethod() {
        var client = mock(AcpClient.class);
        var provider = new UnionpayProvider(client, Clock.fixed(Instant.parse("2026-12-29T06:00:00Z"), ZoneOffset.UTC));
        var identity = new ChannelPaymentIdentity(
                "payment",
                "attempt",
                PaymentBrand.UNIONPAY,
                "revision",
                "a".repeat(64),
                "20261229120000Q" + "1".repeat(17));
        var target =
                ChannelPaymentTarget.forQuery(identity, PaymentAmounts.cnyAmount(100, "CNY"), PaymentMethod.QR_CODE);
        var data = new HashMap<>(Map.of(
                "txnTime",
                "20261229120000",
                "traceTime",
                "1229120100",
                "txnType",
                "01",
                "txnSubType",
                "07",
                "txnAmt",
                "100",
                "currencyCode",
                "156",
                "queryId",
                "1".repeat(21),
                "respCode",
                "00",
                "origRespCode",
                "03"));
        when(client.exchange(any(), any())).thenReturn(data);
        assertEquals(
                ChannelPaymentOutcome.Kind.UNKNOWN,
                provider.close(null, target, ignored -> {}).kind());
        data.put("origRespCode", "00");
        assertEquals(
                ChannelPaymentOutcome.Kind.SUCCEEDED,
                provider.query(null, target).kind());
        data.put("txnAmt", "101");
        assertThrows(CommonException.class, () -> provider.query(null, target));
        data.put("txnAmt", "100");
        data.put("txnSubType", "01");
        assertThrows(CommonException.class, () -> provider.query(null, target));
    }
}
