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

import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.event.payment.PaymentOutcomeEventDTO;
import io.github.loadup.payment.domain.model.ChannelTransactionClaim;
import io.github.loadup.payment.domain.model.PaymentChannelReceipt;
import io.github.loadup.payment.domain.model.PaymentReceiptDisposition;
import io.github.loadup.payment.domain.model.PaymentRefundCapacity;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.execution.model.PaymentObservation;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Builds claims, capacities and outcome events from accepted payment facts. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface PaymentResultConverter {
    @Mapping(target = "identity", source = "observation.identity")
    @Mapping(target = "source", source = "observation.source")
    @Mapping(target = "receiptKey", source = "observation.receiptKey")
    @Mapping(target = "sourceDigest", source = "observation.sourceDigest")
    @Mapping(target = "observationPayload", source = "payload")
    PaymentChannelReceipt toReceipt(
            String id,
            PaymentObservation observation,
            String factsDigest,
            String payload,
            PaymentReceiptDisposition disposition,
            String reasonCode,
            LocalDateTime receivedAt);

    @Mapping(target = "identity", source = "observation.identity")
    @Mapping(target = "amount", source = "observation.amount")
    @Mapping(target = "channelTransactionNo", source = "observation.channelTransactionNo")
    @Mapping(target = "succeededAt", source = "observation.succeededAt")
    ChannelTransactionClaim toClaim(String id, PaymentObservation observation, String receiptId);

    @Mapping(target = "paymentId", source = "value.payment.id")
    @Mapping(target = "orderId", source = "value.payment.orderId")
    @Mapping(target = "payeeMerchantId", source = "value.payment.payeeMerchantId")
    @Mapping(target = "succeededAmount", source = "value.payment.amount")
    @Mapping(target = "refundedMinor", constant = "0L")
    @Mapping(target = "reservedMinor", constant = "0L")
    @Mapping(target = "version", constant = "0L")
    @Mapping(target = "reserve", ignore = true)
    PaymentRefundCapacity toCapacity(StoredPaymentAcceptance value, LocalDateTime succeededAt);

    @Mapping(target = "paymentId", source = "value.payment.id")
    @Mapping(target = "orderId", source = "value.payment.orderId")
    @Mapping(target = "allocationId", source = "value.payment.allocationId")
    @Mapping(target = "operationId", source = "value.payment.limitOperationId")
    @Mapping(target = "payeeMerchantId", source = "value.payment.payeeMerchantId")
    @Mapping(target = "amountMinor", source = "value.payment.amount.cent")
    @Mapping(target = "currency", source = "value.payment.amount.currencyValue")
    @Mapping(target = "state", source = "value.payment.state")
    @Mapping(target = "paymentVersion", source = "value.payment.version")
    @Mapping(target = "evidenceId", source = "value.terminalEvidenceId")
    @Mapping(target = "financialEvidence", ignore = true)
    @Mapping(target = "withFinancialEvidence", ignore = true)
    PaymentOutcomeEventDTO toEvent(StoredPaymentAcceptance value, boolean executionFenced);

    @Mapping(target = "schemaVersion", constant = "1")
    @Mapping(target = "paymentId", source = "value.payment.id")
    @Mapping(target = "orderId", source = "value.payment.orderId")
    @Mapping(target = "allocationId", source = "value.payment.allocationId")
    @Mapping(target = "operationId", source = "value.payment.limitOperationId")
    @Mapping(target = "payeeMerchantId", source = "value.payment.payeeMerchantId")
    @Mapping(target = "amountMinor", source = "value.payment.amount.cent")
    @Mapping(target = "currency", source = "value.payment.amount.currencyValue")
    @Mapping(target = "state", source = "value.payment.state")
    @Mapping(target = "paymentVersion", source = "value.payment.version")
    @Mapping(target = "terminalEvidenceId", source = "value.terminalEvidenceId")
    @Mapping(target = "activeAttemptId", source = "value.payment.activeAttemptId")
    @Mapping(target = "initiatedAt", source = "value.payment.initiatedAt")
    PaymentFinancialEvidence toFinancialEvidence(
            StoredPaymentAcceptance value, OffsetDateTime succeededAt, boolean executionFenced);

    default OffsetDateTime external(LocalDateTime value) {
        return value == null ? null : BusinessTime.external(value);
    }
}
