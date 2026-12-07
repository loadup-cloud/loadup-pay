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
package io.github.loadup.acquire.app.port;

import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.commercial.terms.AdmittedOrderTermsDTO;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

/** Acquire's frozen payment intent, shared by acceptance and recovery. */
public record PaymentAcceptanceRequest(
        @NotBlank @Size(max = 64) String paymentId,

        @NotBlank @Size(max = 64) String orderId,

        @NotBlank @Size(max = 64) String allocationId,

        @NotBlank @Size(max = 64) String admissionId,

        @NotBlank @Size(max = 64) String payeeMerchantId,

        @Positive long amountMinor,

        @NotBlank @Size(max = 64) @Pattern(regexp = "CNY") String currency,

        @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String requestDigest,

        @NotNull @Valid PaymentChoiceDTO choice,

        @Size(max = 64) @DiagnosticHidden String preparedInputRef,

        @NotNull @Valid AdmittedOrderTermsDTO admittedTerms,

        @NotBlank @Size(max = 256) String subject,

        @NotNull OffsetDateTime payableUntil) {
    public PaymentAcceptanceRequest {
        if (payableUntil != null) {
            payableUntil = payableUntil.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
