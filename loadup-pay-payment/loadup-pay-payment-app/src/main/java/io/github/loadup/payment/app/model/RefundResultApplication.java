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
package io.github.loadup.payment.app.model;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.payment.client.dto.RefundRequestDTO;
import io.github.loadup.payment.domain.model.RefundReceiptDisposition;

/**
 * Outcome of applying one refund observation to the stored refund.
 *
 * @param disposition how the receipt was applied
 * @param receiptId receipt id that recorded the observation
 * @param request refund request state after application
 */
public record RefundResultApplication(
        RefundReceiptDisposition disposition, String receiptId, RefundRequestDTO request) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
