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

import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.UNSUPPORTED_POLICY;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.commercial.policy.ValidatedCommercialPolicy;
import io.github.loadup.contracts.commercial.terms.AcquiringTermsDTO;
import io.github.loadup.merchantcenter.contract.app.converter.CommercialPolicyConverter;
import io.github.loadup.merchantcenter.contract.app.model.ActivatedLimitPolicy;
import io.github.loadup.merchantcenter.contract.app.port.CollectionGateway.Route;
import jakarta.validation.Validator;
import java.util.List;
import org.springframework.stereotype.Component;

/** Projects a validated policy and its matching receipt into the existing public terms schema. */
@Component
public class AcquiringTermsCompiler {
    private final Validator validator;
    private final CommercialPolicyConverter converter;

    public AcquiringTermsCompiler(Validator validator, CommercialPolicyConverter converter) {
        this.validator = validator;
        this.converter = converter;
    }

    public AcquiringTermsDTO compile(
            String productId, ValidatedCommercialPolicy policy, ActivatedLimitPolicy activation) {
        return compile(productId, policy, activation, null, new Route(null, List.of(), false, null, null, null, null));
    }

    public AcquiringTermsDTO compile(
            String productId,
            ValidatedCommercialPolicy policy,
            ActivatedLimitPolicy activation,
            String storeId,
            Route route) {
        try {
            if (!policy.limits().policyId().equals(activation.policyId())) {
                throw new CommonException(UNSUPPORTED_POLICY);
            }
            var terms = CollectionTerms.apply(converter.toTerms(productId, policy, activation), storeId, route);
            if (terms == null) return null;
            if (!validator.validate(terms).isEmpty()) {
                throw new CommonException(UNSUPPORTED_POLICY);
            }
            return terms;
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new CommonException(UNSUPPORTED_POLICY);
        }
    }
}
