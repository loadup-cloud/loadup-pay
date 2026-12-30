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
package io.github.loadup.merchantcenter.contract.infrastructure.client;

import static io.github.loadup.contracts.commercial.error.ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.merchantcenter.client.command.MerchantActionAuthorizeCommand;
import io.github.loadup.merchantcenter.client.enums.MerchantAction;
import io.github.loadup.merchantcenter.client.error.CustomerResultCodeEnum;
import io.github.loadup.merchantcenter.client.facade.MerchantEligibilityFacade;
import io.github.loadup.merchantcenter.contract.app.model.AdmissionEligibility;
import io.github.loadup.merchantcenter.contract.app.port.CustomerEligibilityLookup;
import io.github.loadup.merchantcenter.contract.infrastructure.converter.AdmissionEligibilityConverter;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

@Component
public class LocalEligibilityLookup implements CustomerEligibilityLookup {
    private final AdmissionEligibilityConverter contracts;
    private final MerchantEligibilityFacade merchants;

    public LocalEligibilityLookup(MerchantEligibilityFacade merchants, AdmissionEligibilityConverter contracts) {
        this.contracts = contracts;
        this.merchants = merchants;
    }

    @Override
    public AdmissionEligibility authorizeNewOrder(String payee) {
        var data = merchants.authorize(new MerchantActionAuthorizeCommand(payee, MerchantAction.CREATE_ORDER));
        if (data.merchantFactVersion() < 0) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        if (data.allowed()) {
            if (data.merchant() == null
                    || !payee.equals(data.merchant().id())
                    || !data.merchant().active()
                    || data.merchantFactVersion() < 1
                    || data.grantId() == null
                    || data.grantVersion() == null
                    || data.grantVersion() < 1
                    || !"ALLOWED".equals(data.reasonCode())) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
            if (Stream.of(
                            data.merchant().merchantCode(),
                            data.merchant().type(),
                            data.merchant().industry(),
                            data.merchant().country())
                    .anyMatch(value -> value == null || value.isBlank() || value.length() > 1024)) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
        } else if (!(CustomerResultCodeEnum.ACTION_FORBIDDEN.getCode().equals(data.reasonCode())
                        || CustomerResultCodeEnum.MERCHANT_INACTIVE.getCode().equals(data.reasonCode()))
                || data.merchant() != null
                || data.grantId() != null
                || data.grantVersion() != null) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        return contracts.toEligibility(payee, data);
    }
}
