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
package io.github.loadup.contracts.commercial.policy;

import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import java.util.List;
import java.util.Set;

public record CheckoutPolicy(
        boolean staticQrEnabled, boolean singleOptionAutoLaunch, String themeCode, List<Option> optionRules) {
    public record Option(PaymentBrand channel, PaymentMethod method, boolean visible, int priority) {
        public Option {
            PolicyChecks.require(priority >= 1 && priority <= 999);
        }
    }

    public CheckoutPolicy {
        optionRules = List.copyOf(optionRules);
        PolicyChecks.require(Set.of("DEFAULT", "COMPACT").contains(themeCode));
        PolicyChecks.require(!staticQrEnabled || optionRules.stream().anyMatch(Option::visible));
    }
}
