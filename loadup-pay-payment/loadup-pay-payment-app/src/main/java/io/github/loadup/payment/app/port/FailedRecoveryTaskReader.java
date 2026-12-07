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

import io.github.loadup.payment.app.model.PaymentRecoveryInspection;
import io.github.loadup.payment.client.enums.PaymentRecoveryKind;
import java.time.LocalDateTime;
import java.util.List;

/** Locks and pages failed recovery task deliveries. */
public interface FailedRecoveryTaskReader {
    /** Locks only an allow-listed original financial delivery task, on the business transaction. */
    boolean lockDelivery(PaymentRecoveryKind kind, String nativeTaskId);

    List<PaymentRecoveryInspection> find(PaymentRecoveryKind kind, String afterTaskId, int limit, LocalDateTime now);
}
