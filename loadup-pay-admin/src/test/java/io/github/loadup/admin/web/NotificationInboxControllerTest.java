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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import org.junit.jupiter.api.Test;

class NotificationInboxControllerTest {
    private final NotificationInboxHttpService inbox = mock(NotificationInboxHttpService.class);
    private final NotificationInboxController controller = new NotificationInboxController(inbox);

    @Test
    @SuppressWarnings("unchecked")
    void forwardsTheOperatorTokenAndInboxRequestsUnchanged() {
        var authorization = "Bearer operator-token";
        var pageQuery = new NotificationPageQuery(true, 2, 20);
        var read = new NotificationReadCommand("notification-1");
        var archive = new NotificationArchiveCommand("notification-2");
        PageResponse<NotificationViewDTO> page = mock(PageResponse.class);
        SuccessResponse<UnreadCountDTO> unread = mock(SuccessResponse.class);
        SuccessResponse<Void> readResult = mock(SuccessResponse.class);
        SuccessResponse<ReadResultDTO> readAllResult = mock(SuccessResponse.class);
        SuccessResponse<Void> archiveResult = mock(SuccessResponse.class);
        when(inbox.list(authorization, pageQuery)).thenReturn(page);
        when(inbox.unreadCount(authorization, new NotificationUnreadCountQuery()))
                .thenReturn(unread);
        when(inbox.markRead(authorization, read)).thenReturn(readResult);
        when(inbox.markAllRead(authorization, new NotificationReadAllCommand())).thenReturn(readAllResult);
        when(inbox.archive(authorization, archive)).thenReturn(archiveResult);

        assertThat(controller.list(authorization, pageQuery)).isSameAs(page);
        assertThat(controller.unreadCount(authorization, new NotificationUnreadCountQuery()))
                .isSameAs(unread);
        assertThat(controller.markRead(authorization, read)).isSameAs(readResult);
        assertThat(controller.markAllRead(authorization, new NotificationReadAllCommand()))
                .isSameAs(readAllResult);
        assertThat(controller.archive(authorization, archive)).isSameAs(archiveResult);

        verify(inbox).list(authorization, pageQuery);
        verify(inbox).unreadCount(authorization, new NotificationUnreadCountQuery());
        verify(inbox).markRead(authorization, read);
        verify(inbox).markAllRead(authorization, new NotificationReadAllCommand());
        verify(inbox).archive(authorization, archive);
    }
}
