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
package io.github.loadup.payment.infrastructure.client;

import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.limitcenter.client.command.LimitBeginExecutionCommand;
import io.github.loadup.limitcenter.client.command.LimitConfirmCommand;
import io.github.loadup.limitcenter.client.command.LimitExecutionVerifyCommand;
import io.github.loadup.limitcenter.client.command.LimitReleaseCommand;
import io.github.loadup.limitcenter.client.command.LimitReserveCommand;
import io.github.loadup.payment.app.port.LimitBeginExecutionRequest;
import io.github.loadup.payment.app.port.LimitConfirmRequest;
import io.github.loadup.payment.app.port.LimitExecutionVerifyRequest;
import io.github.loadup.payment.app.port.LimitReleaseRequest;
import io.github.loadup.payment.app.port.LimitReserveRequest;
import org.mapstruct.Mapper;

@Mapper(config = LoadUpMapStructConfig.class)
public interface RemoteContractConverter {
    LimitBeginExecutionCommand begin(LimitBeginExecutionRequest request);

    LimitExecutionVerifyCommand verify(LimitExecutionVerifyRequest request);

    LimitReserveCommand reserve(LimitReserveRequest request);

    LimitConfirmCommand confirm(LimitConfirmRequest request);

    LimitReleaseCommand release(LimitReleaseRequest request);
}
