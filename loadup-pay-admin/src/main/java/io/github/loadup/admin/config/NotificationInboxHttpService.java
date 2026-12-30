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
package io.github.loadup.admin.config;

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
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * Forwards the operator's original access token to NotificationCenter so the inbox remains scoped
 * to that operator rather than to a shared service identity.
 */
@HttpExchange(accept = "application/json", contentType = "application/json")
public interface NotificationInboxHttpService {
    @PostExchange("/api/inbox/list")
    PageResponse<NotificationViewDTO> list(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization, @RequestBody NotificationPageQuery request);

    @PostExchange("/api/inbox/unread-count")
    SuccessResponse<UnreadCountDTO> unreadCount(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestBody NotificationUnreadCountQuery request);

    @PostExchange("/api/inbox/read")
    SuccessResponse<Void> markRead(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestBody NotificationReadCommand request);

    @PostExchange("/api/inbox/read-all")
    SuccessResponse<ReadResultDTO> markAllRead(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestBody NotificationReadAllCommand request);

    @PostExchange("/api/inbox/archive")
    SuccessResponse<Void> archive(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestBody NotificationArchiveCommand request);
}
