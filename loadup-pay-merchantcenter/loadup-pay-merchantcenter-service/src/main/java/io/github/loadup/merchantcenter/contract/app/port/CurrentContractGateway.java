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

import io.github.loadup.merchantcenter.contract.app.model.ActivatedLimitPolicy;
import io.github.loadup.merchantcenter.contract.domain.model.ContractRecord;
import io.github.loadup.merchantcenter.contract.domain.model.MerchantContractRevision;
import java.util.Optional;

/** Local primary-database access; no remote calls while the contract header is locked. */
public interface CurrentContractGateway {
    Optional<ContractRecord> lockByProduct(String merchantId, String productId);

    MerchantContractRevision snapshot(ContractRecord header);

    default MerchantContractRevision snapshot(ContractRecord header, int revision) {
        if (revision != header.activeRevision()) {
            throw new IllegalArgumentException("Unexpected contract revision");
        }
        return snapshot(header);
    }

    Optional<ActivatedLimitPolicy> publication(MerchantContractRevision snapshot);
}
