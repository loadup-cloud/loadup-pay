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
package io.github.loadup.merchantcenter.domain.gateway;

import io.github.loadup.commons.domain.PageResult;
import io.github.loadup.merchantcenter.domain.model.Merchant;
import io.github.loadup.merchantcenter.domain.model.MerchantStatus;
import java.util.Optional;

/** Persistence port for merchant profiles. */
public interface MerchantGateway {
    Optional<Merchant> find(String id);

    Optional<Merchant> lock(String id);

    void insert(Merchant merchant);

    void update(Merchant merchant, long expectedRowVersion);

    record Filter(
            String merchantId,
            String code,
            String name,
            String shortName,
            String type,
            String industry,
            String country,
            String province,
            String city,
            MerchantStatus status) {}

    PageResult<Merchant> page(Filter filter, int page, int size);
}
