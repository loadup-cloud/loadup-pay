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
package io.github.loadup.merchantcenter.contract.infrastructure.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.contracts.commercial.limit.LimitPolicyActivationDTO;
import io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.github.loadup.productcenter.client.error.ProductResultCodeEnum;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class LimitPolicyActivationHttpClientTest {
    final LimitCenterHttpService remote = mock(LimitCenterHttpService.class);
    final HttpTemplate http = mock(HttpTemplate.class);
    final LimitPolicyActivationHttpClient client = new LimitPolicyActivationHttpClient(remote, http);

    @BeforeEach
    void setup() {
        doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get())
                .when(http)
                .withDeadline(any(), any());
    }

    @Test
    void transportFailureDoesNotLeakCredentials() {
        var invalid = new IllegalStateException("synthetic-secret");
        when(remote.activate(isNull())).thenThrow(invalid);
        var failure = assertThrows(CommonException.class, () -> client.activate(null, Duration.ofSeconds(2)));
        assertSame(ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE, failure.getResultCode());
        assertSame(invalid, failure.getCause());
        assertFalse(failure.toString().contains("synthetic-secret"));
        verify(remote).activate(isNull());
    }

    @Test
    void remoteBusinessFailureIsNotAnActivationAck() {
        when(remote.activate(isNull())).thenReturn(ServiceResult.failure(LimitCenterResultCodeEnum.POLICY_CONFLICT));
        var failure = assertThrows(CommonException.class, () -> client.activate(null, Duration.ofSeconds(2)));
        assertSame(ProductResultCodeEnum.DEPENDENCY_UNAVAILABLE, failure.getResultCode());
        assertInstanceOf(RemoteBusinessException.class, failure.getCause());
    }

    @Test
    void callOutcomeFailureKeepsHttpClassification() {
        when(remote.activate(isNull())).thenThrow(new HttpCallException(HttpCallException.Kind.REMOTE_AUTH, 401));
        var failure = assertThrows(HttpCallException.class, () -> client.activate(null, Duration.ofSeconds(2)));
        assertSame(HttpCallException.Kind.REMOTE_AUTH, failure.getKind());
        assertEquals(401, failure.getStatusCode());
    }

    @Test
    void forwardsCallerBudgetToTheNamedClientDeadline() {
        when(remote.activate(isNull()))
                .thenReturn(ServiceResult.success(new LimitPolicyActivationDTO(
                        "policy", 1, "hash", OffsetDateTime.parse("2026-10-21T10:00:00+08:00"))));
        client.activate(null, Duration.ofMillis(750));
        verify(http).withDeadline(eq(Duration.ofMillis(750)), any());
    }

    @Test
    void localTransactionCannotRemainOpenAcrossTheActivationCall() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    ProductResultCodeEnum.INVALID_STATE,
                    assertThrows(CommonException.class, () -> client.activate(null, Duration.ofSeconds(2)))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(http, remote);
    }
}
