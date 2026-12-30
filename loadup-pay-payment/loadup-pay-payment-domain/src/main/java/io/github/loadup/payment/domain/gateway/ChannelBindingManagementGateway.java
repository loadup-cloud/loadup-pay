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
package io.github.loadup.payment.domain.gateway;

import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.domain.model.ChannelBindingChangeReceipt;
import io.github.loadup.payment.domain.model.ChannelMerchantBinding;
import io.github.loadup.payment.domain.model.StoredChannelBindingRevision;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Persistence port for publishing and mutating channel bindings. */
public interface ChannelBindingManagementGateway {
    Optional<ChannelMerchantBinding> find(String payee, String bindingCode);

    Optional<ChannelMerchantBinding> lock(String payee, String bindingCode);

    Optional<StoredChannelBindingRevision> revision(String revisionId);

    Optional<ChannelBindingChangeReceipt> receipt(String bindingId, String requestKey);

    void insertHead(ChannelMerchantBinding head);

    void updateHead(ChannelMerchantBinding head, long expectedVersion);

    void insertRevision(StoredChannelBindingRevision revision);

    void insertReceipt(ChannelBindingChangeReceipt receipt);

    record Summary(ChannelMerchantBinding head, Set<PaymentMethod> methods) {}

    List<Summary> summaries(String merchant, String after);
}
