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
package io.github.loadup.cashier.client;

import io.github.loadup.commons.log.annotation.ServiceDigest;

/** Public static QR collection entry points. */
@ServiceDigest
public interface CollectionFacade {
    record Profile(String name, String logoUrl, String wechatAuthorizeUrl, String themeCode) {}

    /** Authorization result returned by the wallet browser callback. Never logs the raw code. */
    record WechatAuthorization(String code, String state) {
        @Override
        public String toString() {
            return "WechatAuthorization[redacted]";
        }
    }

    Profile profile(String codeId);

    String checkout(String codeId, long amountMinor, String nonce, WechatAuthorization authorization);
}
