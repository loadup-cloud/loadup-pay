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

import io.github.loadup.acquire.domain.model.OrderFee;
import io.github.loadup.acquire.domain.model.OrderFeePolicy;
import io.github.loadup.acquire.infrastructure.dataobject.OrderFeeDO;
import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import java.time.LocalDateTime;
import org.mapstruct.BeanMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps order fee and fee adjustment rows to their domain types. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface OrderFeeStorageConverter {
    @Mapping(
            target = "baseAmount",
            expression =
                    "java(io.github.loadup.contracts.payment.PaymentAmounts.cnyAmount(row.getBaseAmountMinor(),row.getCurrency()))")
    @Mapping(
            target = "feeAmount",
            expression =
                    "java(io.github.loadup.contracts.payment.PaymentAmounts.cnyAmount(row.getFeeAmountMinor(),row.getCurrency()))")
    @Mapping(target = "policy", source = "policy")
    @Mapping(target = "adjustedMinor", source = "row.adjustedAmountMinor")
    OrderFee toFee(OrderFeeDO row, OrderFeePolicy policy);

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "state", source = "fee.state")
    @Mapping(target = "rowVersion", source = "rowVersion")
    @Mapping(target = "confirmedAt", source = "confirmedAt")
    OrderFeeDO toConfirmationPatch(OrderFee fee, long rowVersion, LocalDateTime confirmedAt);

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "state", source = "fee.state")
    @Mapping(target = "refundBasisVersion", source = "fee.refundBasisVersion")
    @Mapping(target = "refundBasisMinor", source = "fee.refundBasisMinor")
    @Mapping(target = "adjustedAmountMinor", source = "fee.adjustedMinor")
    @Mapping(target = "rowVersion", source = "rowVersion")
    @Mapping(target = "confirmedAt", source = "confirmedAt")
    OrderFeeDO toProgressPatch(OrderFee fee, long rowVersion, LocalDateTime confirmedAt);
}
