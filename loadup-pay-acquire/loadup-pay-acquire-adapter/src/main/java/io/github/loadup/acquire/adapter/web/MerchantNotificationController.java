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
package io.github.loadup.acquire.adapter.web;

import io.github.loadup.acquire.client.command.MerchantNotificationWakeCommand;
import io.github.loadup.acquire.client.dto.MerchantNotificationDTO;
import io.github.loadup.acquire.client.dto.MerchantNotificationWakeDTO;
import io.github.loadup.acquire.client.facade.MerchantNotificationOperationsFacade;
import io.github.loadup.acquire.client.facade.MerchantNotificationQueryFacade;
import io.github.loadup.acquire.client.query.MerchantNotificationPageQuery;
import io.github.loadup.acquire.client.query.MerchantNotificationWakePageQuery;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.PageResponse;
import io.github.loadup.commons.result.SuccessResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Merchant business notification query and operation endpoints. */
@RestController
@RequestMapping("/api/acquire/notifications")
@Tag(name = "Merchant business notifications")
public class MerchantNotificationController {
    private final MerchantNotificationQueryFacade queries;
    private final MerchantNotificationOperationsFacade operations;

    public MerchantNotificationController(
            MerchantNotificationQueryFacade queries, MerchantNotificationOperationsFacade operations) {
        this.queries = queries;
        this.operations = operations;
    }

    @PostMapping("/detail")
    @Operation(summary = "Read notification delivery metadata within the authenticated merchant scope")
    public ResponseEntity<SuccessResponse<MerchantNotificationDTO>> detail(@Valid @RequestBody IdQuery query) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SuccessResponse.of(queries.detail(query)));
    }

    @PostMapping("/page")
    @Operation(summary = "Page notifications for one collecting merchant")
    public ResponseEntity<PageResponse<MerchantNotificationDTO>> page(
            @Valid @RequestBody MerchantNotificationPageQuery query) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(PageResponse.of(queries.page(query)));
    }

    @PostMapping("/wake")
    @Operation(summary = "Audit and resume the current native task within the frozen business budget; operators only")
    public ResponseEntity<SuccessResponse<MerchantNotificationWakeDTO>> wake(
            @Valid @RequestBody MerchantNotificationWakeCommand command) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(operations.wake(command)));
    }

    @PostMapping("/redeliver-refund")
    @Operation(summary = "Start a new retry window for one exhausted refund notification; operators only")
    public ResponseEntity<SuccessResponse<MerchantNotificationWakeDTO>> redeliverRefund(
            @Valid @RequestBody MerchantNotificationWakeCommand command) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(operations.redeliverRefund(command)));
    }

    @PostMapping("/wakes")
    @Operation(summary = "Page immutable wake decisions for an original notification; operators only")
    public ResponseEntity<PageResponse<MerchantNotificationWakeDTO>> wakes(
            @Valid @RequestBody MerchantNotificationWakePageQuery query) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(PageResponse.of(operations.wakes(query)));
    }
}
