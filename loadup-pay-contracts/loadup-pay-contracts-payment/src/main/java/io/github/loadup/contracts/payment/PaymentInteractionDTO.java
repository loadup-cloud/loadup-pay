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
    @JsonSubTypes.Type(value = NoInteractionDTO.class, name = "NONE"),
    @JsonSubTypes.Type(value = PaymentCodeInteractionDTO.class, name = "PAYMENT_CODE"),
    @JsonSubTypes.Type(value = ChannelIdentityInteractionDTO.class, name = "CHANNEL_IDENTITY"),
    @JsonSubTypes.Type(value = H5SceneInteractionDTO.class, name = "H5_SCENE")
})
/**
 * Sealed payer interaction payload discriminated by the {@code type} JSON property.
 *
 * <p>Each implementation carries the extra context required by one payment method; the permitted
 * set is closed by design.
 */
public sealed interface PaymentInteractionDTO
        permits NoInteractionDTO, PaymentCodeInteractionDTO, ChannelIdentityInteractionDTO, H5SceneInteractionDTO {}
