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

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.json.DiagnosticHidden;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Checkout session as stored, including its hashed page token.
 *
 * @param session checkout session aggregate
 * @param payeeMerchantId payee merchant id
 * @param requestKey idempotency key of the session request
 * @param requestDigest digest of the session request
 * @param tokenHash hash of the page token
 * @param tokenNonce nonce used when hashing the token
 * @param tokenKeyRef reference of the token signing key
 * @param tokenKeyVersion version of the token signing key
 * @param allowedOrigin origin allowed to present the session
 * @param scope order scope the session is bound to
 * @param revokedAt revocation time in the business zone
 * @param rowVersion row version for optimistic concurrency
 */
public record StoredCheckoutSession(
        CheckoutSession session,
        String payeeMerchantId,
        String requestKey,
        String requestDigest,
        @DiagnosticHidden String tokenHash,
        String tokenNonce,
        String tokenKeyRef,
        String tokenKeyVersion,
        String allowedOrigin,
        CheckoutSessionScope scope,
        LocalDateTime revokedAt,
        long rowVersion) {
    public StoredCheckoutSession {
        Objects.requireNonNull(session);
        Objects.requireNonNull(scope);
        DomainChecks.id(payeeMerchantId);
        DomainChecks.text(requestKey, 128);
        DomainChecks.text(tokenKeyRef, 128);
        DomainChecks.id(tokenKeyVersion);
        DomainChecks.text(allowedOrigin, 512);
        require(
                requestDigest != null
                        && requestDigest.matches("[0-9a-f]{64}")
                        && tokenHash != null
                        && tokenHash.matches("[0-9a-f]{64}")
                        && tokenNonce != null
                        && tokenNonce.matches("[0-9a-f]{64}")
                        && rowVersion >= 0
                        && (revokedAt == null || rowVersion > 0)
                        && session.expiresAt().getNano() == 0,
                INVALID_ARGUMENT);
    }

    /** Security revocation is permanent and independent of the session's business terminal state. */
    public StoredCheckoutSession revoke(long expectedVersion, LocalDateTime at) {
        require(expectedVersion == rowVersion, DomainViolation.Reason.CONFLICT);
        Objects.requireNonNull(at);
        if (revokedAt != null) {
            return this;
        }
        return new StoredCheckoutSession(
                session,
                payeeMerchantId,
                requestKey,
                requestDigest,
                tokenHash,
                tokenNonce,
                tokenKeyRef,
                tokenKeyVersion,
                allowedOrigin,
                scope,
                at,
                Math.incrementExact(rowVersion));
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
