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
package io.github.loadup.payment.app.service;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.NOT_FOUND;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.OUTCOME_UNKNOWN;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.payment.app.converter.RefundCallbackObservationConverter;
import io.github.loadup.payment.app.port.ChannelCallbackEndpointResolver;
import io.github.loadup.payment.app.port.RefundChannelCallbackFacade;
import io.github.loadup.payment.app.port.RefundResultCodec;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelNotificationGateway;
import io.github.loadup.payment.domain.gateway.RefundCallbackTargetGateway;
import io.github.loadup.payment.domain.model.RefundReceiptDisposition;
import io.github.loadup.payment.execution.model.ChannelNotificationAcknowledgement;
import io.github.loadup.payment.execution.model.ChannelNotificationInput;
import io.github.loadup.payment.execution.model.RefundObservation;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Refund notifications trigger original-request queries; only committed refund facts permit ACK.
 */
@Service
public class RefundChannelCallbackService implements RefundChannelCallbackFacade {
    private final ChannelCallbackEndpointResolver endpoints;
    private final RefundCallbackTargetGateway targets;
    private final PaymentChannelNotificationGateway notifications;
    private final PaymentChannelGateway channels;
    private final RefundResultService results;
    private final RefundResultCodec facts;
    private final RefundCallbackObservationConverter converter;
    private final PaymentAcceptanceTransactions transactions;

    public RefundChannelCallbackService(
            ChannelCallbackEndpointResolver endpoints,
            RefundCallbackTargetGateway targets,
            PaymentChannelNotificationGateway notifications,
            PaymentChannelGateway channels,
            RefundResultService results,
            RefundResultCodec facts,
            RefundCallbackObservationConverter converter,
            PaymentAcceptanceTransactions transactions) {
        this.endpoints = endpoints;
        this.targets = targets;
        this.notifications = notifications;
        this.channels = channels;
        this.results = results;
        this.facts = facts;
        this.converter = converter;
        this.transactions = transactions;
    }

    @Override
    public ChannelNotificationAcknowledgement receive(String endpointRef, ChannelNotificationInput input) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        var endpoint = endpoints.resolve(endpointRef).orElseThrow(() -> new CommonException(NOT_FOUND));
        boolean accepted;
        try {
            accepted = transactions.guarded(() -> {
                var hint = notifications.identifyRefund(endpoint.channel(), endpoint.bindingRevisionId(), input);
                var target = targets.find(endpoint.bindingRevisionId(), hint.channelRequestNo(), hint.channelRefundNo())
                        .orElseThrow(() -> new CommonException(NOT_FOUND));
                if (target.original().channel() != endpoint.channel()
                        || !target.original().bindingRevisionId().equals(endpoint.bindingRevisionId())
                        || !target.original().channelRequestNo().equals(hint.channelRequestNo())
                        || !target.channelRefundNo().equals(hint.channelRefundNo())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                var verified = notifications.verifyRefund(target, input);
                if (!target.equals(verified.refund())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                // Commit the verified signal before IO. A timeout must not lose it to a concurrent poll.
                if (target.original().channel() == PaymentBrand.WECHAT && !results.rememberWechatNotice(verified)) {
                    return false;
                }
                var query = channels.queryRefund(target);
                if (query == null
                        || query.source() != RefundObservation.Source.QUERY_RESPONSE
                        || !target.refundId().equals(query.refundId())
                        || !target.original().equals(query.original())
                        || !target.channelRefundNo().equals(query.channelRefundNo())
                        || !target.originalChannelTransactionNo().equals(query.originalChannelTransactionNo())
                        || !target.amount().equals(query.amount())
                        || target.original().channel() != PaymentBrand.WECHAT
                                && query.channelRefundTransactionNo() != null
                                && !verified.channelRefundTransactionNo().equals(query.channelRefundTransactionNo())) {
                    throw new CommonException(OUTCOME_UNKNOWN);
                }
                String notificationId = verified.notificationId();
                String key = "refund-notification:"
                        + DigestUtils.sha256(notificationId.getBytes(StandardCharsets.UTF_8).length
                                + ":"
                                + notificationId
                                + facts.factsDigest(query));
                String source = DigestUtils.sha256(
                        "refund-notification-source:" + verified.sourceDigest() + ":" + query.sourceDigest());
                var applied = results.record(converter.toObservation(query, key, source));
                return applied.disposition() != RefundReceiptDisposition.CONFLICT;
            });
        } catch (RuntimeException rejected) {
            accepted = false;
        }
        return notifications.acknowledgement(endpoint.channel(), accepted);
    }
}
