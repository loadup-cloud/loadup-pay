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

import io.github.loadup.acquire.client.command.AcquireRecoveryRetryCommand;
import io.github.loadup.acquire.client.dto.AcquireRecoveryRetryDTO;
import io.github.loadup.acquire.client.dto.AcquireRecoveryTaskDTO;
import io.github.loadup.acquire.client.query.AcquireRecoveryTaskQuery;
import io.github.loadup.commons.log.annotation.ServiceDigest;

/**
 * Audited acquiring task operations; never changes original financial or business attempt
 * identities.
 */
@ServiceDigest
public interface AcquireRecoveryOperationsFacade {
    AcquireRecoveryTaskDTO detail(AcquireRecoveryTaskQuery query);

    AcquireRecoveryRetryDTO retry(AcquireRecoveryRetryCommand command);
}
