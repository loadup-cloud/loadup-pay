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

import io.github.loadup.commons.enums.CommonResultCodeEnum;
import io.github.loadup.commons.enums.ResultStatusEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.PageInfo;
import io.github.loadup.commons.result.Result;
import io.github.loadup.commons.result.ResultCode;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.realtime.client.error.RealtimeResultCodeEnum;
import io.github.loadup.realtime.client.http.MerchantTradeQueryHttpService.TradePageReply;
import java.util.List;
import org.junit.jupiter.api.Test;

class ManagementResponsesTest {
    private enum UnknownCode implements ResultCode {
        UNKNOWN_REMOTE_CODE;

        @Override
        public String getCode() {
            return "UNKNOWN_REMOTE_CODE";
        }

        @Override
        public String getMessage() {
            return "Unknown synthetic code";
        }

        @Override
        public String getStatus() {
            return ResultStatusEnum.FAIL.getCode();
        }
    }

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

    @Test
    void unwrapsInternalServiceSuccess() {
        assertThat(responses.required(() -> ServiceResult.success("payload"))).isEqualTo("payload");
    }

    @Test
    void mapsWhitelistedInternalFailureAndFallsBackForUnknownCode() {
        assertThatThrownBy(() ->
                        responses.required(() -> ServiceResult.failure(PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT)))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure -> assertThat(failure.getResultCode())
                                .isEqualTo(PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT));
        var unknown = new ServiceResult<>(Result.buildFailure(UnknownCode.UNKNOWN_REMOTE_CODE), null);
        assertThatThrownBy(() -> responses.required(() -> unknown))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure -> assertThat(failure.getResultCode()).isEqualTo(CommonResultCodeEnum.SYS_ERROR));
    }

    @Test
    void convertsMalformedInternalResponseIntoSystemFailure() {
        var malformed = new ServiceResult<String>(Result.buildSuccess(), null);
        assertThatThrownBy(() -> responses.required(() -> malformed))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure -> assertThat(failure.getResultCode()).isEqualTo(CommonResultCodeEnum.SYS_ERROR));
    }

    @Test
    void unwrapsWebSuccessAndMapsWebFailures() {
        assertThat(responses.webRequired(() -> SuccessResponse.of("payload"))).isEqualTo("payload");
        var denied = Result.buildFailure(RealtimeResultCodeEnum.QUERY_FORBIDDEN);
        assertThatThrownBy(() -> responses.webRequired(() -> new SuccessResponse<>(denied, null)))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure ->
                                assertThat(failure.getResultCode()).isEqualTo(RealtimeResultCodeEnum.QUERY_FORBIDDEN));
    }

    @Test
    void convertsMalformedWebResponseIntoSystemFailure() {
        assertThatThrownBy(() -> responses.webRequired(() -> null))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure -> assertThat(failure.getResultCode()).isEqualTo(CommonResultCodeEnum.SYS_ERROR));
        var malformed = new SuccessResponse<String>(Result.buildSuccess(), null);
        assertThatThrownBy(() -> responses.webRequired(() -> malformed))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure -> assertThat(failure.getResultCode()).isEqualTo(CommonResultCodeEnum.SYS_ERROR));
    }
}
