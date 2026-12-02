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
package io.github.loadup.oauth2server;

/** Pay-owned identity metadata; OAuth protocol/storage do not depend on these settings. */
final class PayOAuthClientSettings {
    static final String SERVICE = "pay.service.identity";
    static final String PRINCIPAL_TYPE = "pay.service.principal-type";
    static final String MERCHANT = "pay.service.merchant-id";
    static final String ADMIN_SERVICE = "admin";
    static final String ADMIN_SCOPE_PREFIX = "pay:admin:";
    static final String SERVICE_TYPE = "SERVICE";
    static final String MERCHANT_APP = "MERCHANT_APP";
    static final String MERCHANT_TYPE = "MERCHANT";

    private PayOAuthClientSettings() {}
}
