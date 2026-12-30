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
package io.github.loadup.acquire.domain.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.CONFLICT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.contracts.commercial.ContractReference;
import java.util.Objects;

/**
 * Proof that an order passed admission under a merchant contract.
 *
 * @param admissionId admission id
 * @param orderId order id
 * @param payeeMerchantId payee merchant id
 * @param requestDigest digest of the admission request
 * @param contract merchant contract referenced by the admission
 * @param waitSeconds frozen per-payment lifetime for KEEP_PENDING orders
 */
public record OrderAdmissionProof(
        String admissionId,
        String orderId,
        String payeeMerchantId,
        String requestDigest,
        ContractReference contract,
        long waitSeconds,
        String storeId) {
    public OrderAdmissionProof {
        DomainChecks.id(admissionId);
        if (storeId != null) DomainChecks.id(storeId);
        DomainChecks.id(orderId);
        DomainChecks.id(payeeMerchantId);
        DomainChecks.text(requestDigest, 64);
        Objects.requireNonNull(contract);
        require(waitSeconds > 0, DomainViolation.Reason.INVALID_ARGUMENT);
    }

    public void requireBoundTo(String order, String payee, String digest) {
        require(orderId.equals(order) && payeeMerchantId.equals(payee) && requestDigest.equals(digest), CONFLICT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
