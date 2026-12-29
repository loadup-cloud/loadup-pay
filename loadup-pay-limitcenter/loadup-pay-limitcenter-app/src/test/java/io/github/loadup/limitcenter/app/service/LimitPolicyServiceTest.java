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
package io.github.loadup.limitcenter.app.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivateCommand;
import io.github.loadup.contracts.commercial.limit.LimitRuleDTO;
import io.github.loadup.contracts.commercial.terms.RefundAmountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundCountRestorePolicy;
import io.github.loadup.limitcenter.app.security.LimitActor;
import io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum;
import io.github.loadup.limitcenter.domain.model.LimitPolicyHead;
import io.github.loadup.limitcenter.domain.model.RuntimeLimitRule;
import io.github.loadup.merchantcenter.contract.app.service.LimitPolicyCompiler;
import io.github.loadup.productcenter.domain.policy.LimitPolicy;
import java.util.ArrayList;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class LimitPolicyServiceTest {
    final LimitServiceFixture f = new LimitServiceFixture();

    @AfterEach
    void close() {
        f.close();
    }

    @Test
    void aRepeatedOldActivationReturnsItsOriginalAckWithoutUpdatingThresholds() {
        var original = f.policy(1, 100);
        when(f.policies.lockOrCreateHead("policy", "merchant"))
                .thenReturn(new LimitPolicyHead("policy", "merchant", 2, 2));
        when(f.policies.findRevision("policy", 1)).thenReturn(Optional.of(original));
        assertEquals(
                original.activatedAt(),
                f.policyService.activate(f.activation(1, 100)).activatedAt().toLocalDateTime());
        verify(f.policies, never()).lockRule(any());
        verify(f.policies, never()).updateHead(any(), anyLong());
    }

    @Test
    void changedPayloadWithTheSameRevisionConflicts() {
        when(f.policies.lockOrCreateHead("policy", "merchant"))
                .thenReturn(new LimitPolicyHead("policy", "merchant", 1, 1));
        when(f.policies.findRevision("policy", 1)).thenReturn(Optional.of(f.policy(1, 100)));
        var error = assertThrows(CommonException.class, () -> f.policyService.activate(f.activation(1, 200)));
        assertSame(LimitCenterResultCodeEnum.POLICY_CONFLICT, error.getResultCode());
        assertEquals(1, f.manager.rollbacks);
    }

    @Test
    void thresholdRevisionUpdatesRuntimeButNeverTouchesBuckets() {
        var first = f.policy(1, 100);
        var next = f.policy(2, 50);
        when(f.policies.lockOrCreateHead("policy", "merchant"))
                .thenReturn(new LimitPolicyHead("policy", "merchant", 1, 1));
        when(f.policies.findRevision("policy", 1)).thenReturn(Optional.of(first));
        when(f.policies.lockRule(any()))
                .thenReturn(Optional.of(
                        new RuntimeLimitRule("policy", 1, first.rules().getFirst(), 0)));
        assertEquals(2, f.policyService.activate(f.activation(2, 50)).policyVersion());
        verify(f.policies).updateRule(argThat(rule -> rule.rule().threshold() == 50 && rule.rowVersion() == 1), eq(0L));
        verifyNoInteractions(f.reservations);
    }

    @Test
    void activationCannotSkipARevision() {
        when(f.policies.lockOrCreateHead("policy", "merchant"))
                .thenReturn(new LimitPolicyHead("policy", "merchant", 0, 0));
        assertThrows(CommonException.class, () -> f.policyService.activate(f.activation(2, 100)));
        verify(f.policies, never()).insertRevision(any());
    }

    @Test
    void productCenterPolicyActivatesAndChangedRulesCannotReuseItsDigest() {
        var rules = new ArrayList<LimitPolicy.Rule>();
        for (var window : LimitPolicy.Window.values()) {
            for (var metric : LimitPolicy.Metric.values()) {
                boolean enabled = window == LimitPolicy.Window.DAY && metric == LimitPolicy.Metric.AMOUNT;
                rules.add(new LimitPolicy.Rule(window, metric, enabled, enabled ? 100L : null));
            }
        }
        var policy = new LimitPolicy(
                "CNY",
                "INITIATED_AT",
                "policy",
                1,
                false,
                null,
                RefundAmountRestorePolicy.NO_RESTORE,
                RefundCountRestorePolicy.NO_RESTORE,
                rules);
        var request = new LimitPolicyCompiler().compile("merchant", policy);
        var actor = new LimitActor("productcenter", Set.of("pay:limit:activate"));
        var transactions = new LimitTransactions(() -> actor, f.validation.getValidator(), f.manager);
        var receiver = new LimitPolicyService(transactions, f.policies, f.converter, f.clock);
        when(f.policies.lockOrCreateHead("policy", "merchant"))
                .thenReturn(new LimitPolicyHead("policy", "merchant", 0, 0));

        var activation = receiver.activate(request);

        assertEquals(request.policyHash(), activation.policyHash());
        assertEquals(request.policyVersion(), activation.policyVersion());
        verify(f.policies)
                .insertRevision(argThat(revision -> revision.policyHash().equals(request.policyHash())));
        assertEquals(1, f.manager.commits);
        clearInvocations(f.policies);

        var changedRules = new ArrayList<>(request.rules());
        var first = changedRules.getFirst();
        changedRules.set(
                0,
                new LimitRuleDTO(
                        first.ruleScopeId(),
                        first.merchantId(),
                        first.metric(),
                        first.currency(),
                        first.window(),
                        first.weekStart(),
                        first.threshold() + 1,
                        first.enforcementEnabled(),
                        first.meteringEnabled()));
        var stale = new LimitPolicyActivateCommand(
                request.policyId(),
                request.policyVersion(),
                request.policyHash(),
                request.payeeMerchantId(),
                request.refundAmountRestore(),
                request.refundCountRestore(),
                changedRules);

        var error = assertThrows(CommonException.class, () -> receiver.activate(stale));
        assertSame(LimitCenterResultCodeEnum.INVALID_ARGUMENT, error.getResultCode());
        assertEquals(1, f.manager.rollbacks);
        verifyNoInteractions(f.policies);
    }

    @Test
    void theProvidedHashMustMatchTheEntirePolicyAndTrustedTenant() {
        var original = f.activation(1, 100);
        var invalid = new LimitPolicyActivateCommand(
                original.policyId(),
                1,
                "f".repeat(64),
                "merchant",
                original.refundAmountRestore(),
                original.refundCountRestore(),
                original.rules());
        assertThrows(CommonException.class, () -> f.policyService.activate(invalid));
        verifyNoInteractions(f.policies);
    }
}
