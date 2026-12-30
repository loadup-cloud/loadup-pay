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
package io.github.loadup.acquire.app.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.loadup.acquire.client.enums.CheckoutSessionState;
import io.github.loadup.acquire.client.error.AcquireResultCodeEnum;
import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.CheckoutSession;
import io.github.loadup.acquire.domain.model.CheckoutSessionScope;
import io.github.loadup.acquire.domain.model.OrderAdmissionProof;
import io.github.loadup.acquire.domain.model.OrderPaymentPolicy;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.acquire.domain.model.StoredCheckoutSession;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.commercial.ContractReference;
import io.github.loadup.contracts.commercial.admission.AdmissionDecision;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionDTO;
import io.github.loadup.contracts.commercial.terms.AcquiringTermsDTO;
import io.github.loadup.contracts.commercial.terms.ChannelCapabilityDTO;
import io.github.loadup.contracts.commercial.terms.CheckoutTermsDTO;
import io.github.loadup.contracts.commercial.terms.FeeRefundPolicy;
import io.github.loadup.contracts.commercial.terms.FeeTermsDTO;
import io.github.loadup.contracts.commercial.terms.LimitPolicyRefDTO;
import io.github.loadup.contracts.commercial.terms.NotificationTermsDTO;
import io.github.loadup.contracts.commercial.terms.OrderTermsDTO;
import io.github.loadup.contracts.commercial.terms.PaymentTermsDTO;
import io.github.loadup.contracts.commercial.terms.RefundAllocationPolicy;
import io.github.loadup.contracts.commercial.terms.RefundAmountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundCountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundTermsDTO;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

final class CheckoutFixtures {
    static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 21, 12, 0, 0, 123456000);
    static final String OWNER = "a".repeat(64);
    static final String TOKEN = "session." + "A".repeat(43);
    static final String ORIGIN = "https://pay.example";

    static Clock clock(LocalDateTime now) {
        return Clock.fixed(now.atZone(BusinessTime.zone()).toInstant(), BusinessTime.zone());
    }

    static StoredAcquireOrder order(AcquireOrderState state, UnpaidOrderAction action, LocalDateTime due) {
        long paid = state == AcquireOrderState.PAID ? 10000 : state == AcquireOrderState.PENDING ? 2000 : 0;
        var order = new AcquireOrder(
                "order",
                "merchant",
                PaymentAmounts.cnyAmount(10000, "CNY"),
                paid,
                0,
                paid > 0 ? 1 : 0,
                0,
                state,
                due,
                action,
                new OrderPaymentPolicy(1, 100000, null, true),
                0,
                0);
        return order(order);
    }

    static StoredAcquireOrder order(AcquireOrder order) {
        return order(order, 600);
    }

    static StoredAcquireOrder order(AcquireOrder order, long waitSeconds) {
        var reference = new ContractReference("contract", 1, 1, "snapshot", "b".repeat(64));
        return new StoredAcquireOrder(
                order,
                "M001",
                "<script>plain title</script>",
                new OrderAdmissionProof("admission", "order", "merchant", "c".repeat(64), reference, waitSeconds, null),
                NOW.minusMinutes(1),
                OWNER,
                "snapshot-id",
                "admission-json",
                "d".repeat(64));
    }

    static OrderAdmissionDTO admission() {
        return admission(true);
    }

    static OrderAdmissionDTO admission(boolean partialAllowed) {
        return admission(partialAllowed, UnpaidOrderAction.CLOSE);
    }

    static OrderAdmissionDTO admission(boolean partialAllowed, UnpaidOrderAction action) {
        return admission(partialAllowed, action, 86400);
    }

    static OrderAdmissionDTO admission(boolean partialAllowed, UnpaidOrderAction action, long refundWindowSeconds) {
        return admission(partialAllowed, action, refundWindowSeconds, List.of(PaymentBrand.WECHAT));
    }

    static OrderAdmissionDTO admission(
            boolean partialAllowed, UnpaidOrderAction action, long refundWindowSeconds, List<PaymentBrand> channels) {
        return new OrderAdmissionDTO(
                "admission",
                "order",
                "merchant",
                AdmissionDecision.ADMITTED,
                "ALLOW",
                "c".repeat(64),
                "contract",
                1,
                1L,
                "snapshot",
                "b".repeat(64),
                BusinessTime.external(NOW.minusMinutes(1)),
                BusinessTime.external(NOW.plusMinutes(5)),
                terms(partialAllowed, action, refundWindowSeconds, channels));
    }

    static StoredCheckoutSession session(CheckoutSessionState state, LocalDateTime expiry) {
        return new StoredCheckoutSession(
                new CheckoutSession("session", "order", state, expiry.truncatedTo(ChronoUnit.SECONDS)),
                "merchant",
                "request",
                "e".repeat(64),
                "f".repeat(64),
                "b".repeat(64),
                "checkout",
                "v1",
                ORIGIN,
                new CheckoutSessionScope(
                        1, OWNER, "return-v1", Set.of("ORDER_SUMMARY", "PAYMENT_START", "PAYMENT_PROGRESS")),
                null,
                0);
    }

    static AcquiringTermsDTO terms() {
        return terms(true, UnpaidOrderAction.CLOSE, 86400, List.of(PaymentBrand.WECHAT));
    }

    private static AcquiringTermsDTO terms(
            boolean partialAllowed, UnpaidOrderAction action, long refundWindowSeconds, List<PaymentBrand> channels) {
        return new AcquiringTermsDTO(
                2,
                "scope",
                new CheckoutTermsDTO(false, false, "DEFAULT", List.of()),
                new OrderTermsDTO(600, 3600, action, false, 0, 300),
                new PaymentTermsDTO(1, 100000, null, true),
                new FeeTermsDTO(new BigDecimal("0.003"), 0, RoundingMode.HALF_UP, 0, null, FeeRefundPolicy.NO_RETURN),
                new RefundTermsDTO(true, partialAllowed, refundWindowSeconds, RefundAllocationPolicy.FIFO),
                new NotificationTermsDTO(false, null, null, 1000, 1, BigDecimal.valueOf(2), 60, 5, 3600),
                new LimitPolicyRefDTO(
                        "policy",
                        1,
                        "e".repeat(64),
                        false,
                        null,
                        RefundAmountRestorePolicy.NO_RESTORE,
                        RefundCountRestorePolicy.NO_RESTORE),
                channels.stream()
                        .map(channel -> new ChannelCapabilityDTO(channel, AccessMode.DIRECT, Set.of(PaymentMethod.H5)))
                        .toList(),
                "routing-v1",
                "return-v1",
                null,
                null,
                null,
                null,
                null);
    }

    static void assertReadSnapshot() {
        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
        assertEquals(
                Integer.valueOf(TransactionDefinition.ISOLATION_REPEATABLE_READ),
                TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
    }

    static void assertRejectsOuterTransaction(Runnable query) {
        new TransactionTemplate(new UnitTransactions())
                .executeWithoutResult(status -> assertEquals(
                        AcquireResultCodeEnum.INVALID_STATE,
                        assertThrows(CommonException.class, query::run).getResultCode()));
    }

    static final class UnitTransactions extends AbstractPlatformTransactionManager {
        int commits;
        int rollbacks;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object value, TransactionDefinition definition) {}

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commits++;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbacks++;
        }
    }
}
