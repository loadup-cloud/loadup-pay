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
package io.github.loadup.realtime.infrastructure.converter;

import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.realtime.domain.model.ProjectionReceipt;
import io.github.loadup.realtime.domain.model.TradeOrderProjection;
import io.github.loadup.realtime.domain.model.TradePaymentProjection;
import io.github.loadup.realtime.domain.model.TradeRefundProjection;
import io.github.loadup.realtime.domain.model.TradeRefundRequestProjection;
import io.github.loadup.realtime.domain.model.TradeRefundSummary;
import io.github.loadup.realtime.infrastructure.dataobject.ProjectionReceiptDO;
import io.github.loadup.realtime.infrastructure.dataobject.TradeOrderDO;
import io.github.loadup.realtime.infrastructure.dataobject.TradePaymentDO;
import io.github.loadup.realtime.infrastructure.dataobject.TradeRefundDO;
import io.github.loadup.realtime.infrastructure.dataobject.TradeRefundRequestDO;
import io.github.loadup.realtime.infrastructure.dataobject.TradeSummaryDO;
import org.mapstruct.BeanMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps trade projections to and from their persistence rows. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface TradeStorageConverter {
    @Mapping(target = "id", source = "id")
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "businessCreatedAt", source = "value.orderCreatedAt")
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    TradeOrderDO toDO(String id, TradeOrderProjection value, String contentHash, String payload);

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "contentHash", source = "contentHash")
    @Mapping(target = "payload", source = "payload")
    @Mapping(target = "snapshotAt", source = "value.snapshotAt")
    @Mapping(target = "state", source = "value.state")
    TradeOrderDO toPatch(TradeOrderProjection value, String contentHash, String payload);

    @Mapping(target = "id", source = "id")
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "businessCreatedAt", source = "value.initiatedAt")
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    TradePaymentDO toDO(String id, TradePaymentProjection value, String contentHash, String payload);

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "contentHash", source = "contentHash")
    @Mapping(target = "payload", source = "payload")
    @Mapping(target = "snapshotAt", source = "value.snapshotAt")
    @Mapping(target = "state", source = "value.state")
    TradePaymentDO toPatch(TradePaymentProjection value, String contentHash, String payload);

    @Mapping(target = "id", source = "id")
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "businessCreatedAt", source = "value.refundCreatedAt")
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    TradeRefundDO toDO(String id, TradeRefundProjection value, String contentHash, String payload);

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "contentHash", source = "contentHash")
    @Mapping(target = "payload", source = "payload")
    @Mapping(target = "snapshotAt", source = "value.snapshotAt")
    @Mapping(target = "state", source = "value.state")
    TradeRefundDO toPatch(TradeRefundProjection value, String contentHash, String payload);

    @Mapping(target = "id", source = "id")
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    TradeSummaryDO toDO(String id, TradeRefundSummary value, String contentHash, String payload);

    @Mapping(target = "id", source = "id")
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "businessCreatedAt", source = "value.refundCreatedAt")
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    TradeRefundRequestDO toDO(String id, TradeRefundRequestProjection value, String contentHash, String payload);

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "contentHash", source = "contentHash")
    @Mapping(target = "payload", source = "payload")
    @Mapping(target = "snapshotAt", source = "value.snapshotAt")
    @Mapping(target = "state", source = "value.state")
    TradeRefundRequestDO toPatch(TradeRefundRequestProjection value, String contentHash, String payload);

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "contentHash", source = "contentHash")
    @Mapping(target = "payload", source = "payload")
    @Mapping(target = "snapshotAt", source = "value.snapshotAt")
    TradeSummaryDO toPatch(TradeRefundSummary value, String contentHash, String payload);

    ProjectionReceipt toReceipt(ProjectionReceiptDO row);

    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    ProjectionReceiptDO toDO(ProjectionReceipt value);
}
