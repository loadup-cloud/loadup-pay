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
package io.github.loadup.contracts.commercial.admission;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.contracts.commercial.terms.AcquiringTermsDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

/**
 * Immutable admission decision shared with the payment side of the order flow.
 *
 * <p>An admitted order carries the compiled acquiring terms and the hashes that identify the
 * commercial snapshot they were derived from. Timestamps are normalized to the business zone.
 *
 * @param admissionId stable admission record id
 * @param orderId admitted order id
 * @param payeeMerchantId payee merchant that owns the order
 * @param decision current admission state
 * @param reasonCode machine-readable reason associated with the decision
 * @param requestDigest digest of the admission request used for idempotent replay
 * @param contractId commercial contract used to compile the terms
 * @param revision contract revision used to compile the terms
 * @param generation contract generation used to compile the terms
 * @param snapshotHash hash of the commercial snapshot the terms were compiled from
 * @param compiledTermsHash hash of the compiled terms
 * @param admittedAt admission timestamp in the business zone
 * @param materializeBefore deadline for materializing the order, in the business zone
 * @param terms compiled acquiring terms offered to the admitted order
 */
public record OrderAdmissionDTO(
        @Schema(description = "Admission id") @Size(max = 64) String admissionId,

        @Schema(description = "Order id") @Size(max = 64) String orderId,

        @Schema(description = "Payee merchant id") @Size(max = 64) String payeeMerchantId,

        @Schema(description = "Decision") AdmissionDecision decision,
        @Schema(description = "Reason code") @Size(max = 64) String reasonCode,

        @Schema(description = "Request digest") @Size(max = 64) String requestDigest,

        @Schema(description = "Contract id") @Size(max = 64) String contractId,
        @Schema(description = "Revision") Integer revision,
        @Schema(description = "Generation") Long generation,

        @Schema(description = "Snapshot hash") @Size(max = 128) String snapshotHash,

        @Schema(description = "Compiled terms hash") @Size(max = 64) String compiledTermsHash,

        @Schema(description = "Admitted at") OffsetDateTime admittedAt,
        @Schema(description = "Materialize before") OffsetDateTime materializeBefore,
        @Schema(description = "Terms") @Valid AcquiringTermsDTO terms) {
    public OrderAdmissionDTO {
        if (admittedAt != null) {
            admittedAt = admittedAt.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
        if (materializeBefore != null) {
            materializeBefore =
                    materializeBefore.atZoneSameInstant(BusinessTime.zone()).toOffsetDateTime();
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
