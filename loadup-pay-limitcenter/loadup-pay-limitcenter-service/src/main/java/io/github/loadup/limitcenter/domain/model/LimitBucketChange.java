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
package io.github.loadup.limitcenter.domain.model;

import static io.github.loadup.commons.error.DomainViolation.Reason.INVALID_ARGUMENT;
import static io.github.loadup.commons.error.DomainViolation.require;

import io.github.loadup.commons.json.ToStringAsJson;
import java.util.Objects;

/**
 * Requested change to a limit bucket during reservation.
 *
 * @param key bucket key
 * @param requested amount to reserve
 * @param threshold rule threshold applied to the bucket
 * @param enforce whether the threshold blocks the reservation
 */
public record LimitBucketChange(LimitBucketKey key, long requested, long threshold, boolean enforce) {
    public LimitBucketChange {
        Objects.requireNonNull(key);
        require(requested > 0 && threshold >= 0, INVALID_ARGUMENT);
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
