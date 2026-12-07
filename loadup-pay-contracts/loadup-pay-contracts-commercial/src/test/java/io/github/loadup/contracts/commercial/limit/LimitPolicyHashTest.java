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
package io.github.loadup.contracts.commercial.limit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import io.github.loadup.contracts.commercial.terms.RefundAmountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundCountRestorePolicy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LimitPolicyHashTest {
    private LimitRuleDTO rule(String scope, long threshold) {
        return new LimitRuleDTO(
                scope, "merchant", LimitMetric.AMOUNT, "CNY", LimitWindowType.MONTH, 1, threshold, true, true);
    }

    private LimitPolicyActivateCommand command(int version, List<LimitRuleDTO> rules) {
        return new LimitPolicyActivateCommand(
                "policy",
                version,
                "a".repeat(64),
                "merchant",
                RefundAmountRestorePolicy.NO_RESTORE,
                RefundCountRestorePolicy.NO_RESTORE,
                rules);
    }

    @Test
    void inputOrderingDoesNotChangeTheCanonicalHash() {
        var first = rule("first", 100);
        var second = rule("second", 200);
        assertEquals(
                LimitPolicyHash.compute(command(1, List.of(first, second))),
                LimitPolicyHash.compute(command(1, List.of(second, first))));
    }

    @Test
    void revisionAndPayloadAreBoundToTheHash() {
        var command = command(1, List.of(rule("scope", 100)));
        assertNotEquals(LimitPolicyHash.compute(command), LimitPolicyHash.compute(command(2, command.rules())));
    }

    @Test
    void integerValuesAboveDoublePrecisionRemainDistinct() {
        assertNotEquals(
                LimitPolicyHash.compute(command(1, List.of(rule("scope", 9007199254740992L)))),
                LimitPolicyHash.compute(command(1, List.of(rule("scope", 9007199254740993L)))));
    }

    @Test
    void multiByteUtf8FieldsProduceTheFixedCanonicalDigest() {
        var amount = new LimitRuleDTO(
                "范围-α", "商户-α", LimitMetric.AMOUNT, "CNY", LimitWindowType.LIFETIME, 1, 9007199254740993L, true, true);
        var count = new LimitRuleDTO(
                "范围-α", "商户-α", LimitMetric.PAYMENT_COUNT, "CNY", LimitWindowType.DAY, 1, 0L, false, true);
        var command = new LimitPolicyActivateCommand(
                "策略-一",
                2,
                "b".repeat(64),
                "商户-α",
                RefundAmountRestorePolicy.ORIGINAL_BUCKETS,
                RefundCountRestorePolicy.NO_RESTORE,
                List.of(amount, count));
        assertEquals(
                "dccb7e3eb8a0e6a15c0e0c6c37ee26167d27b6a6c7a6c4d8caca21c4e49705ce", LimitPolicyHash.compute(command));
    }

    /** Pinned by the pre-existing ProductCenter publication test; guards byte-level compatibility. */
    @Test
    void pinnedV1DigestForPublishedPolicyIsPreserved() {
        var scope = "8fa1b6e035f9cd0c569ac3bb78aca2f979a6dda9282dd131e95e810d02eaf3ba";
        var rules = new ArrayList<LimitRuleDTO>();
        for (var window : LimitWindowType.values()) {
            for (var metric : LimitMetric.values()) {
                rules.add(new LimitRuleDTO(scope, "merchant", metric, "CNY", window, 1, 0L, false, true));
            }
        }
        var command = new LimitPolicyActivateCommand(
                "policy",
                1,
                "0".repeat(64),
                "merchant",
                RefundAmountRestorePolicy.NO_RESTORE,
                RefundCountRestorePolicy.NO_RESTORE,
                rules);
        assertEquals(
                "ff62d62eecf3cb02906b1d47e8985e1300731feee0cbbe46f9fae227fd2602bc", LimitPolicyHash.compute(command));
    }
}
