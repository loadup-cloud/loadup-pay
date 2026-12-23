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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

class ChannelPaymentWindowTest {
    @Test
    void checksTheExactWholeSecondSentToTheProvider() {
        var now = OffsetDateTime.parse("2026-10-21T12:00:00+08:00");
        for (var channel : PaymentBrand.values()) {
            assertTrue(ChannelPaymentWindow.canSubmit(channel, now.toInstant(), now.plusSeconds(60)));
            assertFalse(ChannelPaymentWindow.canSubmit(
                    channel, now.plusNanos(1).toInstant(), now.plusSeconds(60).plusNanos(1)));
        }
    }

    @Test
    void capsAlipayWithoutExtendingShorterDeadlinesOrRestrictingWechat() {
        var start = OffsetDateTime.parse("2026-10-21T12:00:00+08:00");
        var local = start.toLocalDateTime();
        assertEquals(local.plusDays(15), ChannelPaymentWindow.cap(PaymentBrand.ALIPAY, local, local.plusDays(16)));
        assertEquals(local.plusDays(14), ChannelPaymentWindow.cap(PaymentBrand.ALIPAY, local, local.plusDays(14)));
        assertEquals(local.plusDays(16), ChannelPaymentWindow.cap(PaymentBrand.WECHAT, local, local.plusDays(16)));
        assertTrue(ChannelPaymentWindow.canSubmit(PaymentBrand.ALIPAY, start.toInstant(), start.plusDays(15)));
        assertFalse(ChannelPaymentWindow.canSubmit(
                PaymentBrand.ALIPAY, start.toInstant(), start.plusDays(15).plusSeconds(1)));
    }
}
