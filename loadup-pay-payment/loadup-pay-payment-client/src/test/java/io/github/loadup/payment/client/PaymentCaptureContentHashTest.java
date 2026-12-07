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
package io.github.loadup.payment.client;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.payment.client.dto.PaymentCaptureDTO;
import io.github.loadup.payment.client.dto.PaymentLedgerLineDTO;
import io.github.loadup.payment.client.enums.PaymentCaptureState;
import io.github.loadup.payment.client.enums.PaymentLedgerKind;
import io.github.loadup.payment.client.enums.PaymentLedgerStatus;
import io.github.loadup.payment.client.support.PaymentCaptureContentHash;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class PaymentCaptureContentHashTest {
    // SHA-256 of the independently framed v1 capture and payment line below.
    private static final String EXPECTED_SHA256 = "97b9b0ac42614604bcdaee772d2b4a62fa992343f269e77fc1a9123d2e78d723";
    private static final String ACCOUNT_SCOPE_HASH = "a".repeat(64);
    private static final OffsetDateTime STARTED_AT = OffsetDateTime.parse("2026-11-02T03:00:00Z");
    private static final OffsetDateTime FINISHED_AT = OffsetDateTime.parse("2026-11-02T03:00:02Z");

    @Test
    void canonicalCaptureDigestAndArchiveAreStable() throws Exception {
        var lines = List.of(new PaymentLedgerLineDTO(
                1,
                PaymentLedgerKind.PAYMENT,
                "wx-txn-123",
                null,
                "merchant-pay-456",
                12345,
                "CNY",
                PaymentLedgerStatus.SUCCEEDED,
                OffsetDateTime.parse("2026-11-02T03:00:01Z"),
                "payment-789",
                "receipt-012",
                2));
        var contentHash = PaymentCaptureContentHash.compute(
                "capture-2026-11-02",
                PaymentBrand.WECHAT,
                ACCOUNT_SCOPE_HASH,
                LocalDate.of(2026, 11, 2),
                "wechat-trade-all-20260116",
                "Asia/Shanghai",
                STARTED_AT,
                FINISHED_AT,
                lines);
        var capture = new PaymentCaptureDTO(
                "capture-2026-11-02",
                PaymentBrand.WECHAT,
                ACCOUNT_SCOPE_HASH,
                LocalDate.of(2026, 11, 2),
                "wechat-trade-all-20260116",
                "Asia/Shanghai",
                PaymentCaptureState.SEALED,
                STARTED_AT,
                FINISHED_AT,
                1L,
                12345L,
                0L,
                0L,
                contentHash,
                null,
                null,
                1,
                null,
                "SUCCEEDED",
                null,
                null);

        assertThat(contentHash).isEqualTo(EXPECTED_SHA256);
        var archive = PaymentCaptureContentHash.archive(capture, lines, 4096);
        assertThat(archive).hasSize(408);
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive)))
                .isEqualTo(EXPECTED_SHA256);
        assertThat(PaymentCaptureContentHash.matches(capture, lines)).isTrue();
    }
}
