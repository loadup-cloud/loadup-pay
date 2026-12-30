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
package io.github.loadup.realtime.app.converter;

import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.runtime.mapping.LoadUpMapStructConfig;
import io.github.loadup.contracts.event.acquire.OrderSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentSnapshotEventDTO;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundSnapshotEventDTO;
import io.github.loadup.realtime.client.dto.ProjectionAckDTO;
import io.github.loadup.realtime.client.dto.TradeLocationDTO;
import io.github.loadup.realtime.client.dto.TradeOrderDTO;
import io.github.loadup.realtime.client.dto.TradePaymentDTO;
import io.github.loadup.realtime.client.dto.TradeRefundDTO;
import io.github.loadup.realtime.client.dto.TradeRefundRequestDTO;
import io.github.loadup.realtime.domain.model.ProjectionReceipt;
import io.github.loadup.realtime.domain.model.SourceVersion;
import io.github.loadup.realtime.domain.model.TradeLocation;
import io.github.loadup.realtime.domain.model.TradeOrderProjection;
import io.github.loadup.realtime.domain.model.TradePaymentProjection;
import io.github.loadup.realtime.domain.model.TradeRefundProjection;
import io.github.loadup.realtime.domain.model.TradeRefundRequestProjection;
import io.github.loadup.realtime.domain.model.TradeRefundSummary;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps order, payment and refund snapshot events to trade projections. */
@Mapper(config = LoadUpMapStructConfig.class)
public interface TradeProjectionConverter {
    TradeLocationDTO toLocation(TradeLocation location);

    @Mapping(target = "paidMinor", source = "value.paidAmountMinor")
    @Mapping(target = "reservedMinor", source = "value.paymentReservedMinor")
    @Mapping(
            target = "amount",
            expression = "java(io.github.loadup.contracts.payment.PaymentAmounts.cnyAmount(value.amountMinor(),"
                    + " value.currency()))")
    @Mapping(target = "source", source = "source")
    TradeOrderProjection toOrder(OrderSnapshotEventDTO value, SourceVersion source, LocalDateTime snapshotAt);

    @Mapping(
            target = "amount",
            expression = "java(io.github.loadup.contracts.payment.PaymentAmounts.cnyAmount(value.amountMinor(),"
                    + " value.currency()))")
    @Mapping(target = "source", source = "source")
    TradePaymentProjection toPayment(PaymentSnapshotEventDTO value, SourceVersion source, LocalDateTime snapshotAt);

    @Mapping(
            target = "amount",
            expression = "java(io.github.loadup.contracts.payment.PaymentAmounts.cnyAmount(value.amountMinor(),"
                    + " value.currency()))")
    @Mapping(target = "source", source = "source")
    TradeRefundProjection toRefund(RefundSnapshotEventDTO value, SourceVersion source, LocalDateTime snapshotAt);

    @Mapping(
            target = "amount",
            expression = "java(io.github.loadup.contracts.payment.PaymentAmounts.cnyAmount(value.amountMinor(),"
                    + " value.currency()))")
    TradeRefundRequestProjection toRefundRequest(
            RefundRequestSnapshotDTO value, SourceVersion source, LocalDateTime snapshotAt);

    @Mapping(target = "reservedMinor", source = "value.refundReservedMinor")
    @Mapping(target = "source", source = "source")
    TradeRefundSummary toSummary(OrderRefundSummaryEventDTO value, SourceVersion source, LocalDateTime snapshotAt);

    @Mapping(target = "amountMinor", source = "amount.cent")
    @Mapping(target = "currency", source = "amount.currencyValue")
    @Mapping(target = "paidAmountMinor", source = "paidMinor")
    @Mapping(target = "paymentReservedMinor", source = "reservedMinor")
    @Mapping(target = "sourceVersion", source = "source.number")
    OrderSnapshotEventDTO toEvent(TradeOrderProjection value);

    @Mapping(target = "amountMinor", source = "amount.cent")
    @Mapping(target = "currency", source = "amount.currencyValue")
    @Mapping(target = "sourceVersion", source = "source.number")
    PaymentSnapshotEventDTO toEvent(TradePaymentProjection value);

    @Mapping(target = "amountMinor", source = "amount.cent")
    @Mapping(target = "currency", source = "amount.currencyValue")
    @Mapping(target = "sourceVersion", source = "source.number")
    RefundSnapshotEventDTO toEvent(TradeRefundProjection value);

    @Mapping(target = "amountMinor", source = "amount.cent")
    @Mapping(target = "currency", source = "amount.currencyValue")
    @Mapping(target = "sourceVersion", source = "source.number")
    RefundRequestSnapshotDTO toEvent(TradeRefundRequestProjection value);

    @Mapping(target = "refundReservedMinor", source = "reservedMinor")
    @Mapping(target = "refundSummaryVersion", source = "source.number")
    OrderRefundSummaryEventDTO toEvent(TradeRefundSummary value);

    @Mapping(target = "amountMinor", source = "value.amount.cent")
    @Mapping(target = "currency", source = "value.amount.currencyValue")
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "location", source = "location")
    TradePaymentDTO toDTO(TradePaymentProjection value, TradeLocation location);

    @Mapping(target = "amountMinor", source = "value.amount.cent")
    @Mapping(target = "currency", source = "value.amount.currencyValue")
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "location", source = "location")
    TradeRefundDTO toDTO(TradeRefundProjection value, TradeLocation location);

    @Mapping(target = "amountMinor", source = "value.amount.cent")
    @Mapping(target = "currency", source = "value.amount.currencyValue")
    @Mapping(target = "sourceVersion", source = "value.source.number")
    @Mapping(target = "location", source = "location")
    TradeRefundRequestDTO toRequestDTO(TradeRefundRequestProjection value, TradeLocation location);

    @Mapping(target = "orderId", source = "order.orderId")
    @Mapping(target = "payeeMerchantId", source = "order.payeeMerchantId")
    @Mapping(target = "merchantOrderNo", source = "order.merchantOrderNo")
    @Mapping(target = "amountMinor", source = "order.amount.cent")
    @Mapping(target = "currency", source = "order.amount.currencyValue")
    @Mapping(target = "paidAmountMinor", source = "order.paidMinor")
    @Mapping(target = "paymentReservedMinor", source = "order.reservedMinor")
    @Mapping(target = "state", source = "order.state")
    @Mapping(target = "orderCreatedAt", source = "order.orderCreatedAt")
    @Mapping(target = "orderSourceVersion", source = "order.source.number")
    @Mapping(target = "snapshotAt", source = "order.snapshotAt")
    @Mapping(target = "location", source = "location")
    TradeOrderDTO toOrderDTO(
            TradeLocation location,
            TradeOrderProjection order,
            Long refundedMinor,
            Long netReceivedMinor,
            Long refundSourceVersion,
            TradeOrderDTO.AmountStatus amountStatus);

    @Mapping(target = "accepted", constant = "true")
    ProjectionAckDTO toAck(ProjectionReceipt receipt);

    default OffsetDateTime external(LocalDateTime value) {
        return value == null ? null : BusinessTime.external(value);
    }

    default LocalDateTime local(OffsetDateTime value) {
        return value == null ? null : BusinessTime.local(value).truncatedTo(ChronoUnit.MICROS);
    }
}
