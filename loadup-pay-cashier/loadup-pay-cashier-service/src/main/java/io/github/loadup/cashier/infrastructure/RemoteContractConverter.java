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
package io.github.loadup.cashier.infrastructure;

import io.github.loadup.cashier.client.command.CashierPaymentRecoverCommand;
import io.github.loadup.cashier.client.command.CashierPaymentStartCommand;
import io.github.loadup.cashier.client.dto.CashierOrderDTO;
import io.github.loadup.cashier.client.dto.CashierPaymentDTO;
import io.github.loadup.cashier.client.dto.CashierPaymentRecoveryDTO;
import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import org.mapstruct.Mapper;

@Mapper(config = LoadUpMapStructConfig.class)
public interface RemoteContractConverter {
    io.github.loadup.acquire.client.command.CashierPaymentStartCommand command(CashierPaymentStartCommand source);

    io.github.loadup.acquire.client.command.CashierPaymentRecoverCommand command(CashierPaymentRecoverCommand source);

    CashierOrderDTO order(io.github.loadup.acquire.client.dto.CashierOrderDTO source);

    CashierPaymentDTO payment(io.github.loadup.acquire.client.dto.CashierPaymentDTO source);

    CashierPaymentRecoveryDTO recovery(io.github.loadup.acquire.client.dto.CashierPaymentRecoveryDTO source);
}
