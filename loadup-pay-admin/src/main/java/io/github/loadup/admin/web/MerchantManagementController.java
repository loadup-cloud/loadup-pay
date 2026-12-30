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
package io.github.loadup.admin.web;

import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.PageResponse;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.merchantcenter.client.command.MerchantActionGrantCommand;
import io.github.loadup.merchantcenter.client.command.MerchantActionGrantRevokeCommand;
import io.github.loadup.merchantcenter.client.command.MerchantCreateCommand;
import io.github.loadup.merchantcenter.client.command.MerchantRelationshipCreateCommand;
import io.github.loadup.merchantcenter.client.command.MerchantRelationshipRevokeCommand;
import io.github.loadup.merchantcenter.client.command.MerchantStatusCommand;
import io.github.loadup.merchantcenter.client.command.MerchantUpdateCommand;
import io.github.loadup.merchantcenter.client.dto.MerchantActionGrantDTO;
import io.github.loadup.merchantcenter.client.dto.MerchantDTO;
import io.github.loadup.merchantcenter.client.dto.MerchantRelationshipDTO;
import io.github.loadup.merchantcenter.client.http.MerchantManagementHttpService;
import io.github.loadup.merchantcenter.client.query.MerchantPageQuery;
import jakarta.validation.Valid;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Merchant management endpoints. */
@RestController
@RequestMapping("/api/merchantmng")
public class MerchantManagementController {
    private static final Pattern ORIGIN = Pattern.compile("https://[A-Za-z0-9.-]+(?::[0-9]{1,5})?");

    private final MerchantManagementHttpService center;
    private final ManagementResponses responses;

    public MerchantManagementController(MerchantManagementHttpService center, ManagementResponses responses) {
        this.center = center;
        this.responses = responses;
    }

    @PostMapping("/merchants/create")
    @PreAuthorize("hasAuthority('merchant:write')")
    public SuccessResponse<MerchantDTO> create(@Valid @RequestBody MerchantCreateCommand request) {
        return SuccessResponse.of(responses.required(() -> center.create(request)));
    }

    @PostMapping("/merchants/update")
    @PreAuthorize("hasAuthority('merchant:write')")
    public SuccessResponse<MerchantDTO> update(@Valid @RequestBody MerchantUpdateCommand request) {
        return SuccessResponse.of(responses.required(() -> center.update(request)));
    }

    @PostMapping("/merchants/page")
    @PreAuthorize("hasAuthority('merchant:read')")
    public PageResponse<MerchantDTO> page(@Valid @RequestBody MerchantPageQuery request) {
        return PageResponse.of(responses.required(() -> center.page(request)));
    }

    @PostMapping("/merchants/detail")
    @PreAuthorize("hasAuthority('merchant:read')")
    public SuccessResponse<MerchantDTO> detail(@Valid @RequestBody IdQuery request) {
        return SuccessResponse.of(responses.required(() -> center.detail(request)));
    }

    @PostMapping("/merchants/status")
    @PreAuthorize("hasAuthority('merchant:manage')")
    public SuccessResponse<MerchantDTO> status(@Valid @RequestBody MerchantStatusCommand request) {
        return SuccessResponse.of(responses.required(() -> center.status(request)));
    }

    @PostMapping("/relationships/create")
    @PreAuthorize("hasAuthority('pay:customer:manage')")
    public SuccessResponse<MerchantRelationshipDTO> createRelationship(
            @Valid @RequestBody MerchantRelationshipCreateCommand request) {
        return SuccessResponse.of(responses.required(() -> center.createRelationship(request)));
    }

    @PostMapping("/relationships/revoke")
    @PreAuthorize("hasAuthority('pay:customer:manage')")
    public SuccessResponse<MerchantRelationshipDTO> revokeRelationship(
            @Valid @RequestBody MerchantRelationshipRevokeCommand request) {
        return SuccessResponse.of(responses.required(() -> center.revokeRelationship(request)));
    }

    @PostMapping("/grants/static-checkout")
    @PreAuthorize("hasAuthority('pay:customer:manage')")
    public SuccessResponse<List<MerchantActionGrantDTO>> staticCheckoutGrants(@Valid @RequestBody IdQuery merchant) {
        return SuccessResponse.of(responses.required(() -> center.staticCheckoutGrants(merchant)));
    }

    @PostMapping("/grants/create")
    @PreAuthorize("hasAuthority('pay:customer:manage')")
    public SuccessResponse<MerchantActionGrantDTO> grant(@Valid @RequestBody MerchantActionGrantCommand request) {
        return SuccessResponse.of(responses.required(() -> center.grant(request)));
    }

    @PostMapping("/grants/revoke")
    @PreAuthorize("hasAuthority('pay:customer:manage')")
    public SuccessResponse<MerchantActionGrantDTO> revokeGrant(
            @Valid @RequestBody MerchantActionGrantRevokeCommand request) {
        return SuccessResponse.of(responses.required(() -> center.revokeGrant(request)));
    }

    @PostMapping("/merchants/collection-url")
    @PreAuthorize("hasAuthority('merchant:read')")
    public SuccessResponse<String> collectionUrl(
            @Valid @RequestBody IdQuery request, @Value("${CASHIER_PUBLIC_ORIGIN:}") String origin) {
        if (!validOrigin(origin)) {
            throw new IllegalStateException("Public cashier origin unavailable");
        }
        var code = responses.required(() -> center.code(request));
        return SuccessResponse.of(origin + "/collect?codeId=" + URLEncoder.encode(code, StandardCharsets.UTF_8));
    }

    private static boolean validOrigin(String value) {
        if (value == null || !ORIGIN.matcher(value).matches()) return false;
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            if (!"https".equals(uri.getScheme()) || host == null || host.isBlank()) return false;
            int port = uri.getPort();
            return !host.toLowerCase(Locale.ROOT).endsWith(".example.com")
                    && !"example.com".equalsIgnoreCase(host)
                    && uri.getRawUserInfo() == null
                    && (uri.getRawPath() == null || uri.getRawPath().isEmpty())
                    && uri.getRawQuery() == null
                    && uri.getRawFragment() == null
                    && (port == -1 || (port >= 1 && port <= 65535));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
