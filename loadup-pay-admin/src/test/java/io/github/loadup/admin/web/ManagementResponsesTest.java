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
import io.github.loadup.commons.result.Result;
import io.github.loadup.commons.result.ResultCode;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.realtime.client.error.RealtimeResultCodeEnum;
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
    void unwrapsInternalServiceSuccess() {
        assertThat(responses.required(() -> ServiceResult.success("payload"))).isEqualTo("payload");
    }

    @Test
    void mapsWhitelistedInternalFailureAndFallsBackForUnknownCode() {
        assertThatThrownBy(() ->
                        responses.required(() -> ServiceResult.failure(PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT)))
                .isInstanceOfSatisfying(RemoteBusinessException.class, failure -> {
                    assertThat(failure.getResultCode()).isEqualTo(PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT);
                    assertThat(failure.getRemoteCode()).isEqualTo(PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT.getCode());
                    assertThat(failure).hasNoCause();
                });
        assertThatThrownBy(
                        () -> responses.required(() -> ServiceResult.failure(RealtimeResultCodeEnum.QUERY_FORBIDDEN)))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure ->
                                assertThat(failure.getResultCode()).isEqualTo(RealtimeResultCodeEnum.QUERY_FORBIDDEN));
        var unknown = new ServiceResult<>(Result.buildFailure(UnknownCode.UNKNOWN_REMOTE_CODE), null);
        assertThatThrownBy(() -> responses.required(() -> unknown))
                .isInstanceOfSatisfying(
                        CommonException.class,
                        failure -> assertThat(failure.getResultCode()).isEqualTo(CommonResultCodeEnum.SYS_ERROR));
    }

    @Test
    void convertsMalformedInternalResponseIntoSystemFailure() {
        assertThatThrownBy(() -> responses.required(() -> null))
                .isInstanceOfSatisfying(CommonException.class, failure -> {
                    assertThat(failure.getResultCode()).isEqualTo(CommonResultCodeEnum.SYS_ERROR);
                    assertThat(failure.getCause()).isInstanceOf(HttpCallException.class);
                });
        var malformed = new ServiceResult<String>(Result.buildSuccess(), null);
        assertThatThrownBy(() -> responses.required(() -> malformed))
                .isInstanceOfSatisfying(CommonException.class, failure -> {
                    assertThat(failure.getResultCode()).isEqualTo(CommonResultCodeEnum.SYS_ERROR);
                    assertThat(failure.getCause()).isInstanceOf(HttpCallException.class);
                });
    }

    @Test
    void preservesUnexpectedRequestFailureAsSystemFailureCause() {
        var root = new IllegalStateException("request failed");
        assertThatThrownBy(() -> responses.required(() -> {
                    throw root;
                }))
                .isInstanceOfSatisfying(CommonException.class, failure -> {
                    assertThat(failure.getResultCode()).isEqualTo(CommonResultCodeEnum.SYS_ERROR);
                    assertThat(failure.getCause()).isSameAs(root);
                });
    }
}
