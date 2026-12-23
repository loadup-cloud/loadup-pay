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
import io.github.loadup.contracts.payment.PaymentActionDTO;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentOutcomeDTO;
import io.github.loadup.contracts.payment.PaymentSettlementFactsDTO;
import io.github.loadup.payment.domain.model.PaymentOrder;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps stored payment acceptances to execution and outcome DTOs. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface PaymentAcceptanceConverter {
    @Mapping(target = "action", source = "action")
    PaymentExecutionDTO withAction(PaymentExecutionDTO value, PaymentActionDTO action);

    @Mapping(target = "payment", source = "payment")
    @Mapping(target = "limitOperationId", source = "value.payment.limitOperationId")
    @Mapping(target = "payeeMerchantId", source = "value.payment.payeeMerchantId")
    PaymentSettlementFactsDTO toSettlementFacts(
            StoredPaymentAcceptance value, PaymentExecutionDTO payment, boolean executionFenced);

    @Mapping(target = "payment", source = "payment")
    @Mapping(target = "operationId", source = "stored.payment.limitOperationId")
    @Mapping(target = "payeeMerchantId", source = "stored.payment.payeeMerchantId")
    PaymentOutcomeDTO toOutcome(
            PaymentExecutionDTO payment,
            boolean executionFenced,
            StoredPaymentAcceptance stored,
            LocalDateTime succeededAt);

    @Mapping(target = "paymentId", source = "payment.id")
    @Mapping(target = "orderId", source = "payment.orderId")
    @Mapping(target = "allocationId", source = "payment.allocationId")
    @Mapping(target = "amountMinor", source = "payment.amount.cent")
    @Mapping(target = "currency", source = "payment.amount.currencyValue")
    @Mapping(target = "state", source = "payment.state")
    @Mapping(target = "activeAttemptId", source = "payment.activeAttemptId")
    @Mapping(target = "initiatedAt", source = "payment.initiatedAt")
    @Mapping(target = "version", source = "payment.version")
    @Mapping(target = "action", ignore = true)
    PaymentExecutionDTO toDTO(StoredPaymentAcceptance value);

    @Mapping(target = "terminalEvidenceId", ignore = true)
    StoredPaymentAcceptance toStored(
            PaymentOrder payment,
            String admissionId,
            String requestDigest,
            String callerServiceId,
            String intentPayload,
            String payloadHash);

    default OffsetDateTime external(LocalDateTime value) {
        return value == null ? null : BusinessTime.external(value);
    }
}
