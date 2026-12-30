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
package io.github.loadup.acquire.infrastructure.converter;

import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.OrderCloseIntent;
import io.github.loadup.acquire.infrastructure.dataobject.AcquireOrderDO;
import io.github.loadup.acquire.infrastructure.dataobject.OrderCloseIntentDO;
import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import java.time.LocalDateTime;
import org.mapstruct.BeanMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps order close intent and receipt rows to their domain types. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface OrderClosureStorageConverter {
    @Mapping(target = "advanceCursor", ignore = true)
    OrderCloseIntent toIntent(OrderCloseIntentDO row);

    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    OrderCloseIntentDO toDO(OrderCloseIntent value);

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "state", source = "state")
    @Mapping(target = "closeEpoch", source = "closeEpoch")
    @Mapping(target = "rowVersion", source = "version")
    @Mapping(target = "storeId", ignore = true)
    @Mapping(target = "storeCode", ignore = true)
    @Mapping(target = "storeName", ignore = true)
    @Mapping(target = "merchantCode", ignore = true)
    @Mapping(target = "merchantName", ignore = true)
    @Mapping(target = "routingProfileRef", ignore = true)
    AcquireOrderDO toClosingPatch(AcquireOrder order);

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "state", source = "order.state")
    @Mapping(target = "rowVersion", source = "order.version")
    @Mapping(target = "closedAt", source = "closedAt")
    @Mapping(target = "storeId", ignore = true)
    @Mapping(target = "storeCode", ignore = true)
    @Mapping(target = "storeName", ignore = true)
    @Mapping(target = "merchantCode", ignore = true)
    @Mapping(target = "merchantName", ignore = true)
    @Mapping(target = "routingProfileRef", ignore = true)
    AcquireOrderDO toClosedPatch(AcquireOrder order, LocalDateTime closedAt);

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "cursorPaymentId", source = "cursorPaymentId")
    @Mapping(target = "rowVersion", source = "rowVersion")
    OrderCloseIntentDO toCursorPatch(OrderCloseIntent intent);
}
