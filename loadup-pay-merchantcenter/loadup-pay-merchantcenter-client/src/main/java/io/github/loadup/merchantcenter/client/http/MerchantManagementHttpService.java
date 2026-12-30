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
package io.github.loadup.merchantcenter.client.http;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.PageDTO;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.merchantcenter.client.command.MerchantActionGrantCommand;
import io.github.loadup.merchantcenter.client.command.MerchantActionGrantRevokeCommand;
import io.github.loadup.merchantcenter.client.command.MerchantCreateCommand;
import io.github.loadup.merchantcenter.client.command.MerchantRelationshipCreateCommand;
import io.github.loadup.merchantcenter.client.command.MerchantRelationshipRevokeCommand;
import io.github.loadup.merchantcenter.client.command.MerchantStatusCommand;
import io.github.loadup.merchantcenter.client.command.MerchantUpdateCommand;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Entry;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Save;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Scope;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Settings;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Store;
import io.github.loadup.merchantcenter.client.dto.MerchantActionGrantDTO;
import io.github.loadup.merchantcenter.client.dto.MerchantDTO;
import io.github.loadup.merchantcenter.client.dto.MerchantRelationshipDTO;
import io.github.loadup.merchantcenter.client.query.MerchantPageQuery;
import java.util.List;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * Declarative HTTP client for internal merchant and authorization management.
 */
@HttpExchange(accept = "application/json", contentType = "application/json")
public interface MerchantManagementHttpService {
    String BASE_PATH = "/api/internal/v1/merchantcenter/management";

    @PostExchange(BASE_PATH + "/merchants/create")
    ServiceResult<MerchantDTO> create(@RequestBody MerchantCreateCommand request);

    @PostExchange(BASE_PATH + "/merchants/update")
    ServiceResult<MerchantDTO> update(@RequestBody MerchantUpdateCommand request);

    @PostExchange(BASE_PATH + "/merchants/page")
    ServiceResult<PageDTO<MerchantDTO>> page(@RequestBody MerchantPageQuery request);

    @PostExchange(BASE_PATH + "/merchants/detail")
    ServiceResult<MerchantDTO> detail(@RequestBody IdQuery request);

    @PostExchange(BASE_PATH + "/merchants/status")
    ServiceResult<MerchantDTO> status(@RequestBody MerchantStatusCommand request);

    @PostExchange(BASE_PATH + "/relationships/create")
    ServiceResult<MerchantRelationshipDTO> createRelationship(@RequestBody MerchantRelationshipCreateCommand request);

    @PostExchange(BASE_PATH + "/relationships/revoke")
    ServiceResult<MerchantRelationshipDTO> revokeRelationship(@RequestBody MerchantRelationshipRevokeCommand request);

    @PostExchange(BASE_PATH + "/grants/static-checkout")
    ServiceResult<List<MerchantActionGrantDTO>> staticCheckoutGrants(@RequestBody IdQuery merchant);

    @PostExchange(BASE_PATH + "/grants/create")
    ServiceResult<MerchantActionGrantDTO> grant(@RequestBody MerchantActionGrantCommand request);

    @PostExchange(BASE_PATH + "/grants/revoke")
    ServiceResult<MerchantActionGrantDTO> revokeGrant(@RequestBody MerchantActionGrantRevokeCommand request);

    @PostExchange(BASE_PATH + "/collections/stores")
    ServiceResult<List<Store>> stores(@RequestBody IdQuery merchant);

    @PostExchange(BASE_PATH + "/collections/settings")
    ServiceResult<Settings> settings(@RequestBody Scope scope);

    @PostExchange(BASE_PATH + "/collections/store")
    ServiceResult<Store> saveStore(@RequestBody Store store);

    @PostExchange(BASE_PATH + "/collections/assign")
    ServiceResult<Entry> assign(@RequestBody Save save);

    @PostExchange(BASE_PATH + "/collections/code")
    ServiceResult<String> code(@RequestBody IdQuery query);
}
