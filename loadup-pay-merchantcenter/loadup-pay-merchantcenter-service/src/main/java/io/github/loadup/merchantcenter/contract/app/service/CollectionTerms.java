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

import io.github.loadup.contracts.commercial.terms.AcquiringTermsDTO;
import io.github.loadup.contracts.commercial.terms.ChannelCapabilityDTO;
import io.github.loadup.merchantcenter.contract.app.port.CollectionGateway.Route;
import java.util.ArrayList;
import java.util.stream.Collectors;

/** Narrow signed capabilities before hashing and persisting the admission. */
final class CollectionTerms {
    private CollectionTerms() {}

    static AcquiringTermsDTO apply(AcquiringTermsDTO terms, String storeId, Route route) {
        if (route.disabled() || (route.profileRef() == null && terms.routingProfileRef() == null)) return null;
        var selected = new ArrayList<ChannelCapabilityDTO>();
        for (var capability : terms.capabilities()) {
            var methods = capability.methods().stream()
                    .filter(method -> route.allows(
                            capability.channel().name(), capability.accessMode().name(), method.name()))
                    .collect(Collectors.toSet());
            if (!methods.isEmpty()) {
                selected.add(new ChannelCapabilityDTO(capability.channel(), capability.accessMode(), methods));
            }
        }
        if (selected.isEmpty()) return null;
        return new AcquiringTermsDTO(
                terms.schemaVersion(),
                terms.productId(),
                terms.checkout(),
                terms.order(),
                terms.payment(),
                terms.fee(),
                terms.refund(),
                terms.notification(),
                terms.limits(),
                selected,
                route.profileRef() == null ? terms.routingProfileRef() : route.profileRef(),
                terms.returnTargetCode(),
                storeId,
                route.storeCode(),
                route.storeName(),
                route.merchantCode(),
                route.merchantName());
    }

    static boolean hasVisibleOption(AcquiringTermsDTO terms) {
        return terms.checkout().optionRules().stream()
                .anyMatch(option -> option.visible()
                        && terms.capabilities().stream()
                                .anyMatch(capability -> capability.channel() == option.channel()
                                        && capability.methods().contains(option.method())));
    }
}
