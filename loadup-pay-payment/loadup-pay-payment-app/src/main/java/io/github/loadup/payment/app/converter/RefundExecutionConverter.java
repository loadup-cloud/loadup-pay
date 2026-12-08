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
import io.github.loadup.payment.domain.model.RefundAcceptanceEvidence;
import io.github.loadup.payment.domain.model.RefundChannelReceipt;
import io.github.loadup.payment.domain.model.RefundReceiptDisposition;
import io.github.loadup.payment.domain.model.RefundTransactionClaim;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.RefundObservation;
import java.time.LocalDateTime;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Builds channel refund execution types from stored refunds and observations. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface RefundExecutionConverter {
    ChannelRefundOutcome toOutcome(RefundObservation observation, String evidenceId);

    RefundChannelReceipt toReceipt(
            String id,
            RefundObservation observation,
            String factsDigest,
            String observationPayload,
            RefundReceiptDisposition disposition,
            String reasonCode,
            LocalDateTime receivedAt);

    @Mapping(target = "original", source = "observation.original")
    RefundTransactionClaim toClaim(String id, RefundObservation observation, String receiptId);

    @Mapping(target = "refundId", source = "observation.refundId")
    @Mapping(target = "original", source = "observation.original")
    @Mapping(target = "originalChannelTransactionNo", source = "observation.originalChannelTransactionNo")
    @Mapping(target = "channelRefundNo", source = "observation.channelRefundNo")
    @Mapping(target = "amount", source = "observation.amount")
    @Mapping(target = "acceptedAt", source = "observation.acceptedAt")
    @Mapping(target = "receiptId", source = "receiptId")
    RefundAcceptanceEvidence toAcceptance(RefundObservation observation, String receiptId);
}
