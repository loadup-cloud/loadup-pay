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
package io.github.loadup.merchantcenter.client.contract.facade;

import io.github.loadup.commons.log.annotation.ServiceDigest;
import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.merchantcenter.client.contract.command.ContractActivateCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractAppendCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractSignCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractStatusCommand;
import io.github.loadup.merchantcenter.client.contract.dto.CheckoutPreviewDTO;
import io.github.loadup.merchantcenter.client.contract.dto.MerchantContractDTO;
import io.github.loadup.merchantcenter.client.contract.query.CheckoutPreviewQuery;
import io.github.loadup.merchantcenter.client.contract.query.ContractHistoryQuery;
import io.github.loadup.merchantcenter.client.contract.query.MerchantContractPageQuery;

/** Merchant contract lifecycle: preview, sign, inspect and change status. */
@ServiceDigest
public interface MerchantContractFacade {
    MerchantContractDTO preview(ContractSignCommand command, String actor);

    MerchantContractDTO sign(ContractSignCommand command, String actor);

    MerchantContractDTO detail(String id);

    PageDTO<MerchantContractDTO> page(MerchantContractPageQuery query);

    MerchantContractDTO changeStatus(ContractStatusCommand command, String actor);

    MerchantContractDTO append(ContractAppendCommand request, String actor);

    MerchantContractDTO activate(ContractActivateCommand request, String actor);

    PageDTO<MerchantContractDTO> history(ContractHistoryQuery request);

    CheckoutPreviewDTO checkoutPreview(CheckoutPreviewQuery query);
}
