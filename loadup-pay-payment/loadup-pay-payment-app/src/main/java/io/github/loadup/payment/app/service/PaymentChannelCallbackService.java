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
import io.github.loadup.commons.log.DigestLog;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.components.database.TransactionGuard;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.app.converter.PaymentCallbackObservationConverter;
import io.github.loadup.payment.app.port.ChannelCallbackEndpointResolver;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.app.port.PaymentChannelCallbackFacade;
import io.github.loadup.payment.app.port.PaymentResultCodec;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentAttemptGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelNotificationGateway;
import io.github.loadup.payment.domain.model.PaymentReceiptDisposition;
import io.github.loadup.payment.execution.model.ChannelNotificationAcknowledgement;
import io.github.loadup.payment.execution.model.ChannelNotificationInput;
import io.github.loadup.payment.execution.model.ChannelPaymentOutcome;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.WechatCodepaySignal;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Service;

/**
 * A signed notification triggers an original-account query; only committed Y3 facts permit the
 * provider ACK.
 */
@Service
public class PaymentChannelCallbackService implements PaymentChannelCallbackFacade {
    private static final System.Logger LOG = System.getLogger(PaymentChannelCallbackService.class.getName());
    private final ChannelCallbackEndpointResolver endpoints;
    private final PaymentAttemptGateway attempts;
    private final PaymentAcceptanceGateway payments;
    private final PaymentChannelNotificationGateway notifications;
    private final PaymentChannelGateway channels;
    private final PaymentResultService results;
    private final PaymentAcceptanceCodec commands;
    private final PaymentResultCodec observations;
    private final PaymentCallbackObservationConverter converter;
    private final PaymentAcceptanceTransactions transactions;

    public PaymentChannelCallbackService(
            ChannelCallbackEndpointResolver endpoints,
            PaymentAttemptGateway attempts,
            PaymentAcceptanceGateway payments,
            PaymentChannelNotificationGateway notifications,
            PaymentChannelGateway channels,
            PaymentResultService results,
            PaymentAcceptanceCodec commands,
            PaymentResultCodec observations,
            PaymentCallbackObservationConverter converter,
            PaymentAcceptanceTransactions transactions) {
        this.endpoints = endpoints;
        this.attempts = attempts;
        this.payments = payments;
        this.notifications = notifications;
        this.channels = channels;
        this.results = results;
        this.commands = commands;
        this.observations = observations;
        this.converter = converter;
        this.transactions = transactions;
    }

    @Override
    public ChannelNotificationAcknowledgement receive(String endpointRef, ChannelNotificationInput input) {
        TransactionGuard.requireAbsent(INVALID_STATE);
        var endpoint = endpoints.resolve(endpointRef).orElseThrow(() -> new CommonException(NOT_FOUND));
        boolean accepted;
        try {
            accepted = transactions.guarded(() -> {
                var hint = notifications.identify(endpoint.channel(), endpoint.bindingRevisionId(), input);
                var stored = attempts.findChannelRequest(endpoint.bindingRevisionId(), hint.channelRequestNo())
                        .orElseThrow(() -> new CommonException(NOT_FOUND));
                var attempt = stored.attempt();
                if (attempt.binding().channel() != endpoint.channel()
                        || !attempt.binding().id().equals(endpoint.bindingRevisionId())
                        || !attempt.channelRequestNo().equals(hint.channelRequestNo())
                        || attempt.executionEpoch() <= 0
                        || stored.submissionStartedAt() == null) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                var payment = payments.find(attempt.paymentId()).orElseThrow(() -> new CommonException(NOT_FOUND));
                commands.decode(payment);
                PaymentExecutionBindings.observable(payment, stored);
                var target = ChannelPaymentTarget.forQuery(attempt.identity(), attempt.amount(), attempt.method());
                var verified = notifications.verify(target, input);
                // Nothing from the unverified hint reaches a channel query or a financial mutation.
                if (!verified.identity().equals(target.identity())
                        || !verified.amount().equals(target.amount())) {
                    throw new CommonException(SNAPSHOT_INVALID);
                }
                DigestLog.request("orderId", payment.payment().orderId());
                DigestLog.request("paymentId", attempt.paymentId());
                boolean codepay =
                        endpoint.channel() == PaymentBrand.WECHAT && attempt.method() == PaymentMethod.PAYMENT_CODE;
                if (codepay) {
                    if (!"SUCCESS".equals(verified.channelStatus())) {
                        throw new CommonException(SNAPSHOT_INVALID);
                    }
                    var signal = WechatCodepaySignal.paidSignal(
                            verified.identity(),
                            verified.amount(),
                            verified.channelTransactionNo(),
                            PaymentObservation.Source.CALLBACK,
                            verified.sourceDigest());
                    if (results.record(signal).disposition() == PaymentReceiptDisposition.CONFLICT) {
                        return false;
                    }
                }
                var query = channels.query(target);
                if (query.source() != PaymentObservation.Source.QUERY_RESPONSE
                        || !target.identity().equals(query.identity())
                        || !target.amount().equals(query.amount())
                        || query.channelTransactionNo() != null
                                && !verified.channelTransactionNo().equals(query.channelTransactionNo())) {
                    throw new CommonException(OUTCOME_UNKNOWN);
                }
                if (codepay && query.kind() != ChannelPaymentOutcome.Kind.SUCCEEDED) {
                    // Preserve REVOKED review markers and require another delivery while unresolved.
                    results.record(query);
                    return false;
                }
                String notificationId = verified.notificationId();
                String facts = observations.factsDigest(query);
                String key = "notification:"
                        + DigestUtils.sha256(
                                notificationId.getBytes(StandardCharsets.UTF_8).length + ":" + notificationId + facts);
                String source = DigestUtils.sha256(
                        "notification-source:" + verified.sourceDigest() + ":" + query.sourceDigest());
                var result = results.record(converter.toObservation(query, key, source));
                return result.disposition() != PaymentReceiptDisposition.CONFLICT;
            });
        } catch (RuntimeException rejected) {
            String code = rejected instanceof CommonException failure
                    ? failure.getResultCode().getCode()
                    : rejected.getClass().getSimpleName();
            LOG.log(System.Logger.Level.WARNING, "Channel callback rejected: {0}", code);
            accepted = false;
        }
        return notifications.acknowledgement(endpoint.channel(), accepted);
    }
}
