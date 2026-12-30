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

import io.github.loadup.admin.config.NotificationInboxHttpService;
import io.github.loadup.commons.result.PageResponse;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.modules.inbox.client.command.NotificationArchiveCommand;
import io.github.loadup.modules.inbox.client.command.NotificationReadAllCommand;
import io.github.loadup.modules.inbox.client.command.NotificationReadCommand;
import io.github.loadup.modules.inbox.client.dto.NotificationViewDTO;
import io.github.loadup.modules.inbox.client.dto.ReadResultDTO;
import io.github.loadup.modules.inbox.client.dto.UnreadCountDTO;
import io.github.loadup.modules.inbox.client.query.NotificationPageQuery;
import io.github.loadup.modules.inbox.client.query.NotificationUnreadCountQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Operator inbox endpoints backed by the internal NotificationCenter API. */
@RestController
@RequestMapping("/api/inbox")
@PreAuthorize("isAuthenticated()")
@Tag(name = "In-App Notifications", description = "Private operator inbox")
public class NotificationInboxController {
    private final NotificationInboxHttpService inbox;

    public NotificationInboxController(NotificationInboxHttpService inbox) {
        this.inbox = inbox;
    }

    @PostMapping("/list")
    @Operation(summary = "List my notifications")
    public PageResponse<NotificationViewDTO> list(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestBody NotificationPageQuery request) {
        return inbox.list(authorization, request);
    }

    @PostMapping("/unread-count")
    @Operation(summary = "Count my unread notifications")
    public SuccessResponse<UnreadCountDTO> unreadCount(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestBody NotificationUnreadCountQuery request) {
        return inbox.unreadCount(authorization, request);
    }

    @PostMapping("/read")
    @Operation(summary = "Mark one notification as read")
    public SuccessResponse<Void> markRead(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestBody NotificationReadCommand request) {
        return inbox.markRead(authorization, request);
    }

    @PostMapping("/read-all")
    @Operation(summary = "Mark all my notifications as read")
    public SuccessResponse<ReadResultDTO> markAllRead(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestBody NotificationReadAllCommand request) {
        return inbox.markAllRead(authorization, request);
    }

    @PostMapping("/archive")
    @Operation(summary = "Archive one notification")
    public SuccessResponse<Void> archive(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestBody NotificationArchiveCommand request) {
        return inbox.archive(authorization, request);
    }
}
