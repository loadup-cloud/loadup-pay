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
package io.github.loadup.productcenter.adapter.web;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.webmvc.InternalApi;
import io.github.loadup.productcenter.app.service.CatalogService;
import io.github.loadup.productcenter.client.dto.PlanSnapshotDTO;
import io.github.loadup.productcenter.client.http.PlanHttpService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@InternalApi
public class PlanController {
    private final CatalogService catalog;

    public PlanController(CatalogService catalog) {
        this.catalog = catalog;
    }

    @PostMapping(PlanHttpService.PATH)
    @PreAuthorize("hasAuthority('pay:product:plan:read') and authentication.credentials.subject == 'merchantcenter'"
            + " and authentication.credentials.getClaimAsString('principal_type') == 'SERVICE'"
            + " and authentication.credentials.getClaimAsString('service_id') == 'merchantcenter'")
    public ServiceResult<PlanSnapshotDTO> fetch(@Valid @RequestBody IdQuery query) {
        return ServiceResult.success(catalog.frozen(query.id()));
    }
}
