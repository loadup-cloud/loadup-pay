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
package io.github.loadup.payment.channel.wechat.protocol;

import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.CHANNEL_CREDENTIAL_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.http.HttpRequestSigner;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.payment.execution.error.ChannelSubmissionRejected;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class WechatProtocolClientTest {
    private final HttpTemplate http = mock(HttpTemplate.class);
    private final WechatCredentialReader credentials = mock(WechatCredentialReader.class);
    private final WechatProtocolCodec codec = mock(WechatProtocolCodec.class);
    private final WechatProtocolClient client = new WechatProtocolClient(http, credentials, codec);
    private final ChannelBindingRevision binding = mock(ChannelBindingRevision.class);

    @Test
    void distinguishesPaymentSigningFromTransportAndQueryFailure() {
        var local = new CommonException(CHANNEL_CREDENTIAL_UNAVAILABLE);
        var original = mock(WechatCredentials.class);
        when(credentials.read(binding)).thenReturn(original);
        when(codec.sign(any(), any(), any(), any(), any())).thenThrow(local);
        when(http.exchange(eq("wechat"), any(), any(), any(HttpRequestSigner.class)))
                .thenAnswer(call -> {
                    HttpRequestSigner signer = call.getArgument(3);
                    signer.sign(
                            HttpMethod.POST,
                            URI.create("https://api.mch.weixin.qq.com/v3/pay/transactions/h5"),
                            new byte[0]);
                    throw new AssertionError();
                })
                .thenThrow(local);
        assertThrows(
                ChannelSubmissionRejected.class,
                () -> client.call(binding, WechatMethod.DIRECT_H5, Map.of(), Map.of(), "{}"));
        assertSame(
                local,
                assertThrows(
                        CommonException.class,
                        () -> client.call(binding, WechatMethod.DIRECT_H5, Map.of(), Map.of(), "{}")));
        when(credentials.read(binding)).thenThrow(local);
        assertSame(
                local,
                assertThrows(
                        CommonException.class,
                        () -> client.call(binding, WechatMethod.PARTNER_QUERY, Map.of(), Map.of(), null)));
        assertThrows(
                ChannelSubmissionRejected.class,
                () -> client.call(binding, WechatMethod.PARTNER_JSAPI, Map.of(), Map.of(), "{}"));
    }
}
