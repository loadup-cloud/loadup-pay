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
package io.github.loadup.payment.app.converter;

import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.payment.execution.model.PaymentObservation;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Builds payment observations from callback queries and receipt metadata. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface PaymentCallbackObservationConverter {
    @Mapping(target = "identity", source = "query.identity")
    @Mapping(target = "kind", source = "query.kind")
    @Mapping(target = "amount", source = "query.amount")
    @Mapping(target = "channelTransactionNo", source = "query.channelTransactionNo")
    @Mapping(target = "succeededAt", source = "query.succeededAt")
    @Mapping(target = "source", constant = "CALLBACK")
    @Mapping(target = "receiptKey", source = "receiptKey")
    @Mapping(target = "sourceDigest", source = "sourceDigest")
    PaymentObservation toObservation(PaymentObservation query, String receiptKey, String sourceDigest);
}
