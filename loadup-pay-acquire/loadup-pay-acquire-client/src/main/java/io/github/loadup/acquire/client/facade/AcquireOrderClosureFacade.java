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
package io.github.loadup.acquire.client.facade;

import io.github.loadup.acquire.client.command.AcquireOrderCloseCommand;
import io.github.loadup.acquire.client.dto.AcquireOrderDTO;
import io.github.loadup.commons.log.annotation.ServiceDigest;

/** Durable order closure; native tasks keep converging in the background. */
@ServiceDigest
public interface AcquireOrderClosureFacade {
    /**
     * Persist closure and drive a bounded batch; native tasks continue CLOSING in the background. A
     * merchant replay must retain the original request key and parameters.
     */
    AcquireOrderDTO close(AcquireOrderCloseCommand command);
}
