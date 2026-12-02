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
package io.github.loadup.payment.infrastructure.channel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.channel.api.facade.ChannelNotificationFacade;
import io.github.loadup.payment.domain.gateway.ChannelBindingGateway;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelNotificationHint;
import io.github.loadup.payment.execution.model.ChannelNotificationInput;
import io.github.loadup.payment.execution.model.WechatAccountIdentity;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PaymentChannelNotificationGatewayImplTest {
    private final ChannelNotificationFacade facade = mock(ChannelNotificationFacade.class);
    private final ChannelBindingGateway bindings = mock(ChannelBindingGateway.class);
    private final PaymentChannelNotificationGatewayImpl gateway =
            new PaymentChannelNotificationGatewayImpl(facade, bindings);
    private final ChannelNotificationInput input =
            new ChannelNotificationInput("application/json", Map.of(), "{}".getBytes(StandardCharsets.UTF_8));
    private final ChannelBindingRevision original = new ChannelBindingRevision(
            "old-revision",
            "merchant",
            PaymentBrand.WECHAT,
            AccessMode.DIRECT,
            "a".repeat(64),
            "credential",
            "v1",
            new WechatAccountIdentity("app", "1900000001", null, null),
            Set.of(PaymentMethod.JSAPI));

    @Test
    void identifiesEncryptedNotificationUsingTrustedTenantAndOriginalEndpointRevision() {
        when(bindings.findRevision("old-revision")).thenReturn(Optional.of(original));
        var expected = new ChannelNotificationHint("original-order");
        when(facade.identify(new ChannelExecutionContext(original), input)).thenReturn(expected);
        assertEquals(expected, gateway.identify(PaymentBrand.WECHAT, "old-revision", input));
        verify(bindings).findRevision("old-revision");
        verify(facade).identify(new ChannelExecutionContext(original), input);
        verifyNoMoreInteractions(bindings, facade);
    }

    @Test
    void refusesMissingOrWrongChannelBindingBeforeDecryptingOrCallingProvider() {
        when(bindings.findRevision("missing")).thenReturn(Optional.empty());
        when(bindings.findRevision("old-revision")).thenReturn(Optional.of(original));
        assertThrows(CommonException.class, () -> gateway.identify(PaymentBrand.WECHAT, "missing", input));
        assertThrows(CommonException.class, () -> gateway.identify(PaymentBrand.ALIPAY, "old-revision", input));
        verifyNoInteractions(facade);
    }

    @Test
    void refusesLocalTransactionBeforeAnyCredentialOrBindingAccess() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(CommonException.class, () -> gateway.identify(PaymentBrand.WECHAT, "old-revision", input));
        } finally {
            TransactionSynchronizationManager.clear();
        }
        verifyNoInteractions(bindings, facade);
    }
}
