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
package io.github.loadup.merchantcenter.contract.app.converter;

import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.contracts.commercial.policy.ChannelPolicy;
import io.github.loadup.contracts.commercial.policy.CheckoutPolicy;
import io.github.loadup.contracts.commercial.policy.FeePolicy;
import io.github.loadup.contracts.commercial.policy.LimitPolicy;
import io.github.loadup.contracts.commercial.policy.NotificationPolicy;
import io.github.loadup.contracts.commercial.policy.OrderPolicy;
import io.github.loadup.contracts.commercial.policy.PaymentPolicy;
import io.github.loadup.contracts.commercial.policy.RefundPolicy;
import io.github.loadup.contracts.commercial.policy.ValidatedCommercialPolicy;
import io.github.loadup.contracts.commercial.terms.AcquiringTermsDTO;
import io.github.loadup.contracts.commercial.terms.ChannelCapabilityDTO;
import io.github.loadup.contracts.commercial.terms.CheckoutTermsDTO;
import io.github.loadup.contracts.commercial.terms.FeeTermsDTO;
import io.github.loadup.contracts.commercial.terms.LimitPolicyRefDTO;
import io.github.loadup.contracts.commercial.terms.NotificationTermsDTO;
import io.github.loadup.contracts.commercial.terms.OrderTermsDTO;
import io.github.loadup.contracts.commercial.terms.PaymentTermsDTO;
import io.github.loadup.contracts.commercial.terms.RefundTermsDTO;
import io.github.loadup.merchantcenter.contract.app.model.ActivatedLimitPolicy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps validated commercial policies to activation commands and client DTOs. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface CommercialPolicyConverter {
    @Mapping(target = "storeId", ignore = true)
    @Mapping(target = "storeCode", ignore = true)
    @Mapping(target = "storeName", ignore = true)
    @Mapping(target = "merchantCode", ignore = true)
    @Mapping(target = "merchantName", ignore = true)
    @Mapping(target = "schemaVersion", constant = "2")
    @Mapping(target = "productId", source = "productId")
    @Mapping(target = "checkout", source = "policy.checkout")
    @Mapping(target = "order", source = "policy.order")
    @Mapping(target = "payment", source = "policy.payment")
    @Mapping(target = "fee", source = "policy.fee")
    @Mapping(target = "refund", source = "policy.refund")
    @Mapping(target = "notification", source = "policy.notification")
    @Mapping(target = "limits", expression = "java(toLimitReference(policy.limits(), activation))")
    @Mapping(target = "capabilities", source = "policy.channels.capabilities")
    @Mapping(target = "routingProfileRef", source = "policy.channels.routingProfileRef")
    @Mapping(target = "returnTargetCode", source = "policy.returnTargetCode")
    AcquiringTermsDTO toTerms(String productId, ValidatedCommercialPolicy policy, ActivatedLimitPolicy activation);

    OrderTermsDTO toOrder(OrderPolicy policy);

    PaymentTermsDTO toPayment(PaymentPolicy policy);

    FeeTermsDTO toFee(FeePolicy policy);

    RefundTermsDTO toRefund(RefundPolicy policy);

    NotificationTermsDTO toNotification(NotificationPolicy policy);

    ChannelCapabilityDTO toCapability(ChannelPolicy.Capability capability);

    @Mapping(target = "policyId", source = "policy.policyId")
    @Mapping(target = "policyVersion", source = "activation.policyVersion")
    @Mapping(target = "policyHash", source = "activation.policyHash")
    @Mapping(target = "parentAggregationEnabled", source = "policy.parentAggregationEnabled")
    @Mapping(target = "parentPolicyRef", source = "policy.parentPolicyRef")
    @Mapping(target = "amountRestore", source = "policy.amountRestore")
    @Mapping(target = "countRestore", source = "policy.countRestore")
    LimitPolicyRefDTO toLimitReference(LimitPolicy policy, ActivatedLimitPolicy activation);

    CheckoutTermsDTO toCheckout(CheckoutPolicy checkout);

    CheckoutTermsDTO.Option toOption(CheckoutPolicy.Option option);
}
