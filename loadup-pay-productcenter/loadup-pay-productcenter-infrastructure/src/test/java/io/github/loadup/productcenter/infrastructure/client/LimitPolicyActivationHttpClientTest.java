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
package io.github.loadup.productcenter.infrastructure.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.Result;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import org.junit.jupiter.api.Test;

class LimitPolicyActivationHttpClientTest {
    final LimitCenterHttpService remote = mock(LimitCenterHttpService.class);
    final LimitPolicyActivationHttpClient client = new LimitPolicyActivationHttpClient(remote);

    @Test
    void transportFailureDoesNotLeakCredentials() {
        when(remote.activate(isNull())).thenThrow(new IllegalStateException("synthetic-secret"));
        var failure = assertThrows(CommonException.class, () -> client.activate(null));
        assertNull(failure.getCause());
        assertFalse(failure.toString().contains("synthetic-secret"));
        verify(remote).activate(isNull());
    }

    @Test
    void remoteBusinessFailureIsNotAnActivationAck() {
        when(remote.activate(isNull()))
                .thenReturn(
                        new SuccessResponse<>(Result.buildFailure(LimitCenterResultCodeEnum.POLICY_CONFLICT), null));
        assertThrows(CommonException.class, () -> client.activate(null));
    }
}
