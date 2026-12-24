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
package io.github.loadup.acquire.app.model;

import io.github.loadup.commons.json.ToStringAsJson;
import java.time.OffsetDateTime;

/**
 * Merchant notification envelope carrying an event body of type {@code T}.
 *
 * @param eventId unique event id
 * @param eventType event type discriminator
 * @param schemaVersion payload schema version
 * @param producer producing service name
 * @param aggregateType aggregate type the event belongs to
 * @param aggregateId aggregate identifier
 * @param aggregateVersion aggregate version at emission
 * @param occurredAt time the event occurred
 * @param data event body
 * @param <T> notification payload type
 */
public record MerchantNotificationBody<T>(
        String eventId,
        String eventType,
        int schemaVersion,
        String producer,
        String aggregateType,
        String aggregateId,
        long aggregateVersion,
        OffsetDateTime occurredAt,
        T data) {
    public static final String PRODUCER = "acquire";

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
