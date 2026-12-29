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
package io.github.loadup.payment.client.dto;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Immutable channel account identity, discriminated by the {@code type} JSON property.
 *
 * <p>Secrets are referenced, never supplied inline.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = UnionpayAccountIdentityDTO.class, name = "UNIONPAY_V1"),
    @JsonSubTypes.Type(value = AlipayAccountIdentityDTO.class, name = "ALIPAY_V1"),
    @JsonSubTypes.Type(value = WechatAccountIdentityDTO.class, name = "WECHAT_V1")
})
@Schema(description = "Immutable channel account identity; secrets are referenced, never supplied inline")
public sealed interface ChannelAccountIdentityDTO
        permits UnionpayAccountIdentityDTO, AlipayAccountIdentityDTO, WechatAccountIdentityDTO {}
