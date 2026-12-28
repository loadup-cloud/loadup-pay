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
package io.github.loadup.productcenter.infrastructure.client;

import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.INVALID_STATE;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.merchantcenter.client.command.MerchantActionAuthorizeCommand;
import io.github.loadup.merchantcenter.client.dto.MerchantEligibilityDTO;
import io.github.loadup.merchantcenter.client.enums.MerchantAction;
import io.github.loadup.merchantcenter.client.error.CustomerResultCodeEnum;
import io.github.loadup.merchantcenter.client.http.CustomerHttpService;
import io.github.loadup.productcenter.app.model.AdmissionEligibility;
import io.github.loadup.productcenter.app.port.CustomerEligibilityLookup;
import io.github.loadup.productcenter.app.security.ProductActorProvider;
import io.github.loadup.productcenter.infrastructure.converter.AdmissionEligibilityConverter;
import java.time.Duration;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Looks up merchant eligibility from the merchant center over HTTP. */
@Component
public class CustomerEligibilityHttpLookup implements CustomerEligibilityLookup {
    private static final Duration ELIGIBILITY_CALL_BUDGET = Duration.ofSeconds(4);
    private final AdmissionEligibilityConverter contracts;
    private final ProductActorProvider actors;
    private final CustomerHttpService customerHttp;
    private final HttpTemplate http;

    public CustomerEligibilityHttpLookup(
            CustomerHttpService customerHttp,
            ProductActorProvider actors,
            AdmissionEligibilityConverter contracts,
            HttpTemplate http) {
        this.contracts = contracts;
        this.customerHttp = customerHttp;
        this.actors = actors;
        this.http = http;
    }

    @Override
    public AdmissionEligibility authorizeNewOrder(String payee) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        var actor = actors.current();
        if (actor.customerAccessToken() == null || actor.customerAccessToken().isBlank()) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        try {
            var command = new MerchantActionAuthorizeCommand(payee, MerchantAction.CREATE_ORDER);
            MerchantEligibilityDTO data = ServiceInvoker.invoke(
                    () -> http.withDeadline(
                            ELIGIBILITY_CALL_BUDGET,
                            () -> customerHttp.authorize("Bearer " + actor.customerAccessToken(), command)),
                    RemoteErrorMapper.none(),
                    DEPENDENCY_UNAVAILABLE);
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
                            || CustomerResultCodeEnum.MERCHANT_INACTIVE
                                    .getCode()
                                    .equals(data.reasonCode()))
                    || data.merchant() != null
                    || data.grantId() != null
                    || data.grantVersion() != null) {
                throw new CommonException(DEPENDENCY_UNAVAILABLE);
            }
            return contracts.toEligibility(payee, data);
        } catch (HttpCallException failure) {
            throw failure;
        } catch (RemoteBusinessException failure) {
            if (CustomerResultCodeEnum.NOT_FOUND.getCode().equals(failure.getRemoteCode())) {
                return contracts.toEligibility(
                        payee,
                        new MerchantEligibilityDTO(
                                false, CustomerResultCodeEnum.NOT_FOUND.getCode(), null, 0, null, null));
            }
            throw new CommonException(DEPENDENCY_UNAVAILABLE, failure);
        } catch (CommonException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            // Never expose remote descriptions or arbitrary codes.
            throw new CommonException(DEPENDENCY_UNAVAILABLE, failure);
        }
    }
}
