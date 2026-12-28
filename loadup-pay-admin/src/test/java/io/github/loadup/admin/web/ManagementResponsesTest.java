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
package io.github.loadup.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.PageInfo;
import io.github.loadup.commons.result.Result;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.realtime.client.error.RealtimeResultCodeEnum;
import io.github.loadup.realtime.client.http.MerchantTradeQueryHttpService.TradePageReply;
import java.util.List;
import org.junit.jupiter.api.Test;

class ManagementResponsesTest {
    private final ManagementResponses responses = new ManagementResponses();

    @Test
    void keepsEmptyPageAndMetadata() {
        var info = new PageInfo(0L, 20L, 1L);
        var page = responses.tradePage(new TradePageReply<>(Result.buildSuccess(), List.of(), info, null));
        assertThat(page.data()).isEmpty();
        assertThat(page.pageInfo()).isEqualTo(info);
    }

    @Test
    void mapsDeniedQueryWithoutPagination() {
        var denied = Result.buildFailure(RealtimeResultCodeEnum.QUERY_FORBIDDEN);
        assertThatThrownBy(() -> responses.tradePage(new TradePageReply<>(denied, null, null, "trace")))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure ->
                                assertThat(failure.getResultCode()).isEqualTo(RealtimeResultCodeEnum.QUERY_FORBIDDEN));
    }

    @Test
    void rejectsSuccessWithoutMetadata() {
        var invalid = new TradePageReply<>(Result.buildSuccess(), List.of(), null, null);
        assertThatThrownBy(() -> responses.tradePage(invalid))
                .isInstanceOfSatisfying(
                        HttpCallException.class,
                        failure -> assertThat(failure.getKind()).isEqualTo(HttpCallException.Kind.RESPONSE_DECODING));
    }
}
