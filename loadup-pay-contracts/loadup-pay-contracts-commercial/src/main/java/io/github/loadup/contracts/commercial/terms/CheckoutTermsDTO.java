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
package io.github.loadup.contracts.commercial.terms;

import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Comparator;
import java.util.List;

public record CheckoutTermsDTO(
        boolean staticQrEnabled,
        boolean singleOptionAutoLaunch,
        @NotNull @Pattern(regexp = "DEFAULT|COMPACT") String themeCode,
        @NotNull List<@Valid Option> optionRules) {
    public record Option(
            @NotNull PaymentBrand channel,
            @NotNull PaymentMethod method,
            boolean visible,
            @Min(1) @Max(999) int priority) {}

    public CheckoutTermsDTO {
        optionRules = optionRules == null
                ? List.of()
                : optionRules.stream()
                        .sorted(Comparator.comparing((Option o) -> o.channel().name())
                                .thenComparing(o -> o.method().name()))
                        .toList();
        if (optionRules.stream()
                        .map(o -> o.channel().name() + "." + o.method().name())
                        .distinct()
                        .count()
                != optionRules.size()) {
            throw new IllegalArgumentException("Duplicate checkout option");
        }
    }

    public boolean visible(PaymentBrand brand, PaymentMethod method) {
        return optionRules.stream()
                .filter(o -> o.channel() == brand && o.method() == method)
                .findFirst()
                .map(Option::visible)
                .orElse(true);
    }
}
