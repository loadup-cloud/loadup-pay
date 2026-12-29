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
package io.github.loadup.contracts.payment;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = FormPostActionDTO.class, name = "FORM_POST"),
    @JsonSubTypes.Type(value = QrActionDTO.class, name = "DISPLAY_QR"),
    @JsonSubTypes.Type(value = NoActionDTO.class, name = "NONE"),
    @JsonSubTypes.Type(value = WaitActionDTO.class, name = "WAIT"),
    @JsonSubTypes.Type(value = RedirectActionDTO.class, name = "REDIRECT"),
    @JsonSubTypes.Type(value = WechatJsapiActionDTO.class, name = "WECHAT_JSAPI"),
    @JsonSubTypes.Type(value = AlipayJsapiActionDTO.class, name = "ALIPAY_JSAPI")
})
/**
 * Sealed action payload discriminated by the {@code type} JSON property.
 *
 * <p>The permitted implementations are the only action shapes consumers must understand; new
 * action types require a new permitted subtype and a matching JSON type name.
 */
public sealed interface PaymentActionDataDTO
        permits FormPostActionDTO,
                QrActionDTO,
                NoActionDTO,
                WaitActionDTO,
                RedirectActionDTO,
                WechatJsapiActionDTO,
                AlipayJsapiActionDTO {}
