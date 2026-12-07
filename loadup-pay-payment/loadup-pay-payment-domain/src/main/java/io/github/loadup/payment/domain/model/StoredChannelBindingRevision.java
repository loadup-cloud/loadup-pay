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
package io.github.loadup.payment.domain.model;

import io.github.loadup.commons.error.DomainViolation;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Stored channel binding revision with its identity digest and publication metadata.
 *
 * @param binding binding revision content
 * @param bindingId binding header id
 * @param revision revision number
 * @param identityHash digest of the stored identity payload
 * @param callerServiceId caller that published the revision
 * @param publishedAt publication time in the business zone
 */
public record StoredChannelBindingRevision(
        ChannelBindingRevision binding,
        String bindingId,
        int revision,
        String identityHash,
        String callerServiceId,
        LocalDateTime publishedAt) {
    public StoredChannelBindingRevision {
        Objects.requireNonNull(binding);
        DomainChecks.id(bindingId);
        DomainChecks.positive(revision);
        DomainChecks.id(callerServiceId);
        Objects.requireNonNull(publishedAt);
        DomainViolation.require(
                identityHash != null && identityHash.matches("[0-9a-f]{64}"), DomainViolation.Reason.INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
