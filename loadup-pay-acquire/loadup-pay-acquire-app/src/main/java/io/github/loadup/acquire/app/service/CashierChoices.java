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

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.acquire.app.port.CashierCapabilities;
import io.github.loadup.acquire.app.port.OrderCreationCodec;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.commercial.admission.OrderAdmissionDTO;
import io.github.loadup.contracts.commercial.terms.CheckoutTermsDTO;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Selects and validates the payment options offered to a cashier. */
@Component
public class CashierChoices {
    private final CashierCapabilities hosted;
    private final OrderCreationCodec admissions;

    public CashierChoices(CashierCapabilities hosted, OrderCreationCodec admissions) {
        this.hosted = hosted;
        this.admissions = admissions;
    }

    public Set<PaymentChoiceDTO> choices(StoredAcquireOrder order, LocalDateTime at) {
        var original = admitted(order);
        if (order.order().availableToPayMinor(at, order.admission().waitSeconds()) == 0) {
            return Set.of();
        }
        return hosted.choices().stream()
                .filter(choice -> original.terms().checkout().visible(choice.channel(), choice.method()))
                .filter(choice -> original.terms().capabilities().stream()
                        .anyMatch(capability -> capability.channel() == choice.channel()
                                && capability.methods().contains(choice.method())))
                .collect(Collectors.toUnmodifiableSet());
    }

    public CheckoutTermsDTO settings(StoredAcquireOrder order) {
        CheckoutTermsDTO settings = admitted(order).terms().checkout();
        if (settings == null) throw new CommonException(SNAPSHOT_INVALID);
        return settings;
    }

    private OrderAdmissionDTO admitted(StoredAcquireOrder order) {
        var original = admissions.decodeAdmission(order.admissionPayload(), order.payloadHash());
        if (original == null
                || !Objects.equals(original.orderId(), order.order().id())
                || !Objects.equals(original.payeeMerchantId(), order.order().payeeMerchantId())
                || !Objects.equals(original.admissionId(), order.admission().admissionId())
                || !Objects.equals(original.requestDigest(), order.admission().requestDigest())
                || original.terms() == null
                || !Objects.equals(original.terms().storeId(), order.admission().storeId())
                || original.terms().order() == null
                || original.terms().checkout() == null
                || original.terms().order().waitSeconds() != order.admission().waitSeconds()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return original;
    }

    public static List<PaymentChoiceDTO> ordered(Set<PaymentChoiceDTO> choices, CheckoutTermsDTO checkout) {
        return choices.stream()
                .sorted(Comparator.comparingInt((PaymentChoiceDTO choice) -> checkout.optionRules().stream()
                                .filter(o -> o.channel() == choice.channel() && o.method() == choice.method())
                                .mapToInt(CheckoutTermsDTO.Option::priority)
                                .findFirst()
                                .orElse(500))
                        .thenComparing(o -> o.channel().name())
                        .thenComparing(o -> o.method().name()))
                .toList();
    }
}
