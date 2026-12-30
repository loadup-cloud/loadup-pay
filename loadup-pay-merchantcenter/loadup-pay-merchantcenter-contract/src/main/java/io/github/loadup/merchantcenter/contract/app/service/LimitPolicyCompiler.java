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
package io.github.loadup.merchantcenter.contract.app.service;

import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.UNSUPPORTED_POLICY;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.commercial.limit.LimitMetric;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivateCommand;
import io.github.loadup.contracts.commercial.limit.LimitPolicyHash;
import io.github.loadup.contracts.commercial.limit.LimitRuleDTO;
import io.github.loadup.contracts.commercial.limit.LimitWindowType;
import io.github.loadup.contracts.commercial.terms.RefundAmountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundCountRestorePolicy;
import io.github.loadup.productcenter.domain.policy.LimitPolicy;
import io.github.loadup.productcenter.domain.policy.ValidatedCommercialPolicy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** Initial merchant policy: all eight stable counters exist, even while enforcement is disabled. */
@Component
public class LimitPolicyCompiler {
    // A plan supplies a template reference. Existing merchants retain their published ID and counters.
    static ValidatedCommercialPolicy forMerchant(String payee, ValidatedCommercialPolicy policy, String existingId) {
        var limits = policy.limits();
        DomainChecks.id(limits.policyId());
        if (limits.policyId().equals(existingId)) {
            return policy;
        }
        String id = DigestUtils.sha256("merchant-policy-v1:" + payee.length() + ":" + payee + ":" + limits.policyId());
        var scoped = new LimitPolicy(
                limits.currency(),
                limits.countingBasis(),
                id,
                limits.weekStart(),
                limits.parentAggregationEnabled(),
                limits.parentPolicyRef(),
                limits.amountRestore(),
                limits.countRestore(),
                limits.rules());
        return new ValidatedCommercialPolicy(
                policy.order(),
                policy.payment(),
                policy.fee(),
                policy.refund(),
                policy.notification(),
                scoped,
                policy.channels(),
                policy.checkout(),
                policy.returnTargetCode(),
                policy.source());
    }

    public LimitPolicyActivateCommand compile(String payee, LimitPolicy policy) {
        try {
            DomainChecks.id(policy.policyId());
            if (policy.parentAggregationEnabled()) {
                throw new CommonException(UNSUPPORTED_POLICY);
            }
            DomainChecks.id(payee);
            String scope = DigestUtils.sha256(
                    "merchant-acquiring-quota-v1:" + payee.getBytes(StandardCharsets.UTF_8).length + ":" + payee);
            List<LimitRuleDTO> rules = new ArrayList<>();
            for (var window : LimitPolicy.Window.values()) {
                for (var metric : LimitPolicy.Metric.values()) {
                    var rule = policy.rule(window, metric);
                    rules.add(new LimitRuleDTO(
                            scope,
                            payee,
                            LimitMetric.valueOf(metric.name()),
                            policy.currency(),
                            LimitWindowType.valueOf(window.name()),
                            policy.weekStart(),
                            rule.threshold() == null ? 0L : rule.threshold(),
                            rule.enabled(),
                            true));
                }
            }
            var unsigned = new LimitPolicyActivateCommand(
                    policy.policyId(),
                    1,
                    "0".repeat(64),
                    payee,
                    RefundAmountRestorePolicy.valueOf(policy.amountRestore().name()),
                    RefundCountRestorePolicy.valueOf(policy.countRestore().name()),
                    rules);
            var command = new LimitPolicyActivateCommand(
                    policy.policyId(),
                    1,
                    LimitPolicyHash.compute(unsigned),
                    payee,
                    unsigned.refundAmountRestore(),
                    unsigned.refundCountRestore(),
                    rules);
            return command;
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new CommonException(UNSUPPORTED_POLICY);
        }
    }
}
