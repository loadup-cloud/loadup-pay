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
package io.github.loadup.acquire.infrastructure.repository;

import io.github.loadup.acquire.app.converter.AcquireOrderConverter;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.client.command.AcquireOrderCreateCommand;
import io.github.loadup.acquire.client.command.DirectPayRecoverCommand;
import io.github.loadup.acquire.client.enums.PaymentInteractionKind;
import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.OrderCreateIntent;
import io.github.loadup.acquire.domain.model.OrderFee;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.money.Money;
import io.github.loadup.commons.time.BusinessTime;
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
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Complete synthetic A1 evidence; creation intents, snapshots, headers and fee rows use actual
 * gateways.
 */
final class AcquiringPersistenceFixtures {
    static final LocalDateTime AT = LocalDateTime.of(2026, 10, 26, 12, 0);
    static final String OWNER = "a".repeat(64);

    static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    static Fixture order(OrderCreationCodec codec, AcquireOrderConverter converter, String mode) {
        return order(codec, converter, mode, true);
    }

    static Fixture order(
            OrderCreationCodec codec, AcquireOrderConverter converter, String mode, boolean partialRefunds) {
        String tenant = id("tenant");
        String orderId = id("order");
        String merchant = id("merchant");
        String merchantNo = id("merchant-no");
        var command = new AcquireOrderCreateCommand(
                merchant, merchantNo, "scope", 10000L, "CNY", "Synthetic acquiring order", null, null);
        String payload;
        String digest;
        if ("DIRECT_PAY".equals(mode)) {
            var direct = new DirectPayRecoverCommand(
                    merchant,
                    merchantNo,
                    "scope",
                    10000L,
                    "CNY",
                    command.subject(),
                    null,
                    "original-first",
                    10000L,
                    new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5),
                    PaymentInteractionKind.NONE,
                    null);
            payload = codec.encodeDirectPay(direct);
            digest = codec.directPayDigest(OWNER, direct);
        } else {
            payload = codec.encodeIntent(command);
            digest = codec.requestDigest(OWNER, command);
        }
        var intent = new OrderCreateIntent(
                id("intent"),
                orderId,
                merchant,
                merchantNo,
                digest,
                OWNER,
                mode,
                null,
                payload,
                "INIT",
                null,
                null,
                null,
                0L);
        var admittedAt = AT.minusMinutes(1);
        var admission = new OrderAdmissionDTO(
                id("admission"),
                orderId,
                merchant,
                AdmissionDecision.ADMITTED,
                "ALLOW",
                digest,
                "contract",
                1,
                1L,
                "snapshot",
                "b".repeat(64),
                BusinessTime.external(admittedAt),
                BusinessTime.external(AT.plusMinutes(5)),
                terms(partialRefunds));
        String admittedPayload = codec.encodeAdmission(admission);
        var aggregate = AcquireOrder.init(
                orderId,
                merchant,
                Money.ofMinor(10000L, "CNY"),
                admittedAt.plusSeconds(600),
                UnpaidOrderAction.CLOSE,
                converter.toPaymentPolicy(admission.terms().payment()));
        var stored = converter.toStored(
                aggregate,
                command,
                converter.toProof(admission),
                admittedAt,
                OWNER,
                id("snapshot"),
                admittedPayload,
                codec.checksum(admittedPayload));
        var fee = OrderFee.init(
                id("fee"),
                orderId,
                aggregate.amount(),
                converter.toFeePolicy(admission.terms().fee()));
        return new Fixture(tenant, intent, stored, fee, codec.encodeFee(fee.policy()), admission);
    }

    private static AcquiringTermsDTO terms(boolean partialRefunds) {
        return new AcquiringTermsDTO(
                2,
                "scope",
                new CheckoutTermsDTO(false, false, "DEFAULT", List.of()),
                new OrderTermsDTO(600L, 3600L, UnpaidOrderAction.CLOSE, false, 0L, 300L),
                new PaymentTermsDTO(1, 100000, null, true),
                new FeeTermsDTO(new BigDecimal("0.003"), 0, RoundingMode.HALF_UP, 0, null, FeeRefundPolicy.NO_RETURN),
                new RefundTermsDTO(true, partialRefunds, 86400L, RefundAllocationPolicy.FIFO),
                new NotificationTermsDTO(false, null, null, 1000, 1, BigDecimal.valueOf(2), 60, 5, 3600),
                new LimitPolicyRefDTO(
                        "policy",
                        1,
                        "e".repeat(64),
                        false,
                        null,
                        RefundAmountRestorePolicy.NO_RESTORE,
                        RefundCountRestorePolicy.NO_RESTORE),
                List.of(new ChannelCapabilityDTO(PaymentBrand.ALIPAY, AccessMode.DIRECT, Set.of(PaymentMethod.H5))),
                "routing-v1",
                "return-v1",
                null,
                null,
                null,
                null,
                null);
    }

    record Fixture(
            String tenant,
            OrderCreateIntent intent,
            StoredAcquireOrder stored,
            OrderFee fee,
            String feePayload,
            OrderAdmissionDTO admission) {
        @Override
        public String toString() {
            return ToStringAsJson.reflectionToString(this);
        }
    }
}
