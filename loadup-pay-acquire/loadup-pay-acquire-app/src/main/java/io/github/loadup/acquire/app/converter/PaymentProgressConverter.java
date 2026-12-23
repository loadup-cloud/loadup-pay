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

import io.github.loadup.acquire.app.port.PaymentAcceptanceRequest;
import io.github.loadup.acquire.client.dto.AcquireOrderDTO;
import io.github.loadup.acquire.client.dto.PaymentProgressDTO;
import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.PaymentOutcomeReceipt;
import io.github.loadup.acquire.domain.model.StoredAcquireOrder;
import io.github.loadup.acquire.domain.model.VerifiedPaymentOutcome;
import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentOutcomeDTO;
import java.time.LocalDateTime;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps stored order payment state to payment progress results. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface PaymentProgressConverter {
    @Mapping(target = "payment", source = "payment")
    @Mapping(target = "operationId", ignore = true)
    @Mapping(target = "payeeMerchantId", ignore = true)
    @Mapping(target = "succeededAt", ignore = true)
    PaymentOutcomeDTO toObserved(PaymentExecutionDTO payment, boolean executionFenced);

    @Mapping(target = "schemaVersion", constant = "1")
    @Mapping(target = ".", source = "payment")
    @Mapping(target = "paymentVersion", source = "payment.version")
    PaymentFinancialEvidence toCollection(PaymentOutcomeDTO outcome);

    @Mapping(
            target = "amount",
            expression =
                    "java(io.github.loadup.contracts.payment.PaymentAmounts.cnyAmount(command.amountMinor(),command.currency()))")
    @Mapping(target = "kind", constant = "NOT_ACCEPTED")
    @Mapping(target = "paymentVersion", constant = "0L")
    @Mapping(target = "evidenceId", source = "noCollectionEvidenceId")
    @Mapping(target = "executionFenced", constant = "true")
    VerifiedPaymentOutcome toNotAccepted(PaymentAcceptanceRequest command, String noCollectionEvidenceId);

    @Mapping(target = "order", source = "order")
    StoredAcquireOrder withOrder(StoredAcquireOrder original, AcquireOrder order);

    PaymentProgressDTO toProgress(PaymentExecutionDTO payment, AcquireOrderDTO order);

    @Mapping(
            target = "amount",
            expression =
                    "java(io.github.loadup.contracts.payment.PaymentAmounts.cnyAmount(payment.amountMinor(),payment.currency()))")
    @Mapping(target = "paymentVersion", source = "payment.version")
    @Mapping(target = "evidenceId", source = "payment.terminalEvidenceId")
    VerifiedPaymentOutcome toOutcome(
            PaymentExecutionDTO payment, VerifiedPaymentOutcome.Kind kind, boolean executionFenced);

    @Mapping(target = "outcome", source = "outcome")
    PaymentOutcomeReceipt toReceipt(
            String id, String allocationId, VerifiedPaymentOutcome outcome, LocalDateTime observedAt);
}
