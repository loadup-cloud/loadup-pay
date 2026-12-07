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
package io.github.loadup.contracts.payment;

import io.github.loadup.commons.json.ToStringAsJson;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/**
 * Close fence state of an order's payment children.
 *
 * @param orderId order id
 * @param closeEpoch close epoch the children are fenced at
 * @param fenced whether the close fence was installed
 * @param allChildrenConverged whether every child reached a terminal state
 * @param unknownCount number of children whose state could not be resolved
 */
public record ParentFenceDTO(
        @Schema(description = "Order id") @Size(max = 64) String orderId,
        @Schema(description = "Close epoch") long closeEpoch,
        @Schema(description = "Fenced") boolean fenced,
        @Schema(description = "All children converged") boolean allChildrenConverged,
        @Schema(description = "Unknown count") int unknownCount) {
    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
