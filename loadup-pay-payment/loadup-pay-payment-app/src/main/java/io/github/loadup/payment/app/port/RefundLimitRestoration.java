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
package io.github.loadup.payment.app.port;

import io.github.loadup.contracts.payment.limit.LimitRestoreDTO;
import io.github.loadup.limitcenter.client.command.LimitRefundRestoreCommand;

/** Port for restoring limit capacity after successful refunds. */
public interface RefundLimitRestoration {
    LimitRestoreDTO restoreRefund(LimitRefundRestoreCommand command);
}
