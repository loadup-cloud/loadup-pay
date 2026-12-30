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
package io.github.loadup.merchantcenter.contract.app.port;

import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Entry;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Save;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Scope;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Settings;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Store;
import java.util.List;

public interface CollectionGateway {
    record Target(String merchantId, String storeId, String storeName) {}

    record Route(
            String profileRef,
            List<String> capabilities,
            boolean disabled,
            String storeCode,
            String storeName,
            String merchantCode,
            String merchantName) {
        public boolean allows(String channel, String access, String method) {
            return !disabled && (profileRef == null || capabilities.contains(channel + "/" + access + "/" + method));
        }
    }

    List<Store> stores(String merchantId);

    Settings settings(Scope scope);

    Store save(Store store);

    Entry assign(Save save);

    String code(String id);

    Target target(String code, String product);

    Route resolve(String merchant, String product, String store);
}
