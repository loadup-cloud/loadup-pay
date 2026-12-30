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
package io.github.loadup.merchantcenter.client.contract.http;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.merchantcenter.client.contract.command.ContractActivateCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractAppendCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractSignCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractStatusCommand;
import io.github.loadup.merchantcenter.client.contract.command.LimitPolicyPublishCommand;
import io.github.loadup.merchantcenter.client.contract.command.LimitPolicyReplayCommand;
import io.github.loadup.merchantcenter.client.contract.dto.LimitPolicyPublicationDTO;
import io.github.loadup.merchantcenter.client.contract.dto.MerchantContractDTO;
import io.github.loadup.merchantcenter.client.contract.query.ContractHistoryQuery;
import io.github.loadup.merchantcenter.client.contract.query.MerchantContractPageQuery;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * Declarative HTTP client for internal catalog, contract and limit publication management.
 */
@HttpExchange(accept = "application/json", contentType = "application/json")
public interface ContractManagementHttpService {
    String BASE_PATH = "/api/internal/v1/merchantcenter/management";

    @PostExchange(BASE_PATH + "/merchant-contracts/preview")
    ServiceResult<MerchantContractDTO> preview(@RequestBody ContractSignCommand request);

    @PostExchange(BASE_PATH + "/merchant-contracts/sign")
    ServiceResult<MerchantContractDTO> sign(@RequestBody ContractSignCommand request);

    @PostExchange(BASE_PATH + "/merchant-contracts/page")
    ServiceResult<PageDTO<MerchantContractDTO>> contractPage(@RequestBody MerchantContractPageQuery request);

    @PostExchange(BASE_PATH + "/merchant-contracts/detail")
    ServiceResult<MerchantContractDTO> contractDetail(@RequestBody IdQuery request);

    @PostExchange(BASE_PATH + "/merchant-contracts/status")
    ServiceResult<MerchantContractDTO> status(@RequestBody ContractStatusCommand request);

    @PostExchange(BASE_PATH + "/limit-publications/publish")
    ServiceResult<LimitPolicyPublicationDTO> publishLimits(@RequestBody LimitPolicyPublishCommand request);

    @PostExchange(BASE_PATH + "/limit-publications/detail")
    ServiceResult<LimitPolicyPublicationDTO> limitPublication(@RequestBody IdQuery request);

    @PostExchange(BASE_PATH + "/limit-publications/replay")
    ServiceResult<LimitPolicyPublicationDTO> replayLimits(@RequestBody LimitPolicyReplayCommand request);

    @PostExchange(BASE_PATH + "/merchant-contracts/append")
    ServiceResult<MerchantContractDTO> append(@RequestBody ContractAppendCommand request);

    @PostExchange(BASE_PATH + "/merchant-contracts/activate")
    ServiceResult<MerchantContractDTO> activate(@RequestBody ContractActivateCommand request);

    @PostExchange(BASE_PATH + "/merchant-contracts/history")
    ServiceResult<PageDTO<MerchantContractDTO>> history(@RequestBody ContractHistoryQuery request);
}
