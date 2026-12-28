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

import io.github.loadup.acquire.domain.model.MerchantNotificationDelivery;
import java.time.Duration;

/**
 * Resolution is local configuration only; sending must never run in a local database transaction.
 * The budget is the caller-owned upper bound on the whole send and must fit within the task lease.
 */
/** Delivers merchant notifications to the merchant endpoint. */
public interface MerchantNotificationTransport {
    default void preflight(MerchantNotificationDelivery delivery) {}

    String fingerprint(MerchantNotificationDelivery delivery);

    boolean send(MerchantNotificationDelivery delivery, Duration budget);
}
