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
package io.github.loadup.limitcenter.client.command;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Releases a reservation after a trusted no-collection outcome.
 *
 * @param operationId operation id
 * @param paymentId payment id
 * @param paymentVersion authoritative payment version
 * @param businessEventId business event id
 * @param noCollectionEvidenceId trusted no-collection evidence id
 * @param reasonCode reason code
 * @param financialEvidence optional signed payment evidence
 */
public record LimitReleaseCommand(
        @Schema(description = "Operation id") @NotBlank @Size(max = 64) String operationId,

        @Schema(description = "Payment id") @NotBlank @Size(max = 64) String paymentId,

        @Schema(description = "Payment version") @Positive long paymentVersion,

        @Schema(description = "Business event id") @NotBlank @Size(max = 64) String businessEventId,

        @Schema(description = "No collection evidence id") @NotBlank @Size(max = 64) String noCollectionEvidenceId,

        @Schema(description = "Reason code") @NotBlank @Size(max = 64) String reasonCode,

        @JsonInclude(JsonInclude.Include.NON_NULL) PaymentFinancialEvidence financialEvidence) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
