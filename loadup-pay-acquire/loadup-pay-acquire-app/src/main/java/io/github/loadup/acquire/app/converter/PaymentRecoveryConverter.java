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
package io.github.loadup.acquire.app.converter;

import io.github.loadup.acquire.app.service.PaymentIntentRecovery;
import io.github.loadup.acquire.client.command.PaymentRecoverCommand;
import io.github.loadup.acquire.client.dto.PaymentProgressDTO;
import io.github.loadup.acquire.client.dto.PaymentRecoveryDTO;
import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps stored payment state and recovery intents to client representations. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface PaymentRecoveryConverter {
    @Mapping(target = "orderId", source = "command.orderId")
    @Mapping(target = "actionKey", source = "command.actionKey")
    @Mapping(target = "state", source = "result.state")
    @Mapping(target = "paymentId", source = "result.paymentId")
    @Mapping(
            target = "accepted",
            expression = "java(progress == null ? null : Boolean.valueOf(progress.payment() != null))")
    @Mapping(target = "progress", source = "progress")
    PaymentRecoveryDTO toDTO(PaymentRecoverCommand command, PaymentIntentRecovery result, PaymentProgressDTO progress);
}
