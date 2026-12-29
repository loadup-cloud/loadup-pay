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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.ACTION_FORBIDDEN;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.IDEMPOTENCY_CONFLICT;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.NOT_FOUND;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.commons.validation.DomainChecks;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.app.security.PaymentActorProvider;
import io.github.loadup.payment.client.command.RefundExecutionCommand;
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.PaymentAcceptanceGateway;
import io.github.loadup.payment.domain.gateway.PaymentResultGateway;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.RefundOrder;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class RefundExecutionAcceptanceService {
    public static final String SCOPE = "pay:payment:refund-execution";
    private final PaymentActorProvider actors;
    private final String acquireService;
    private final ChannelRefundExecutionGateway executions;
    private final PaymentAcceptanceGateway payments;
    private final PaymentResultGateway results;
    private final PaymentAcceptanceTransactions transactions;
    private final RefundRecoveryService recovery;
    private final IdGenerator ids;
    private final Clock clock;

    public RefundExecutionAcceptanceService(
            PaymentActorProvider actors,
            ChannelRefundExecutionGateway executions,
            PaymentAcceptanceGateway payments,
            PaymentResultGateway results,
            PaymentAcceptanceTransactions transactions,
            RefundRecoveryService recovery,
            IdGenerator ids,
            Clock clock,
            @Value("${loadup.modules.payment.acquire-service-id:acquire}") String acquireService) {
        this.actors = actors;
        this.executions = executions;
        this.payments = payments;
        this.results = results;
        this.transactions = transactions;
        this.recovery = recovery;
        this.ids = ids;
        this.clock = clock;
        this.acquireService = acquireService;
    }

    public ChannelRefundExecutionDTO accept(RefundExecutionCommand command) {
        authorize();
        return transactions.writeLocal(() -> {
            var existing = executions.byAllocation(command.refundAllocationId());
            if (existing.isPresent()) {
                var snapshot = existing.get().snapshot();
                if (!snapshot.refundRequestId().equals(command.refundRequestId())
                        || !snapshot.orderId().equals(command.orderId())
                        || !snapshot.paymentId().equals(command.paymentId())
                        || !snapshot.payeeMerchantId().equals(command.payeeMerchantId())
                        || !snapshot.currency().equals(command.currency())
                        || snapshot.amountMinor() != command.amountMinor()) {
                    throw new CommonException(IDEMPOTENCY_CONFLICT);
                }
                return snapshot;
            }
            var original = payments.find(command.paymentId())
                    .orElseThrow(() -> new CommonException(NOT_FOUND))
                    .payment();
            if (original.state() != PaymentState.SUCCEEDED
                    || !original.orderId().equals(command.orderId())
                    || !original.payeeMerchantId().equals(command.payeeMerchantId())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var claim = results.attemptClaim(original.successfulAttemptId())
                    .orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
            if (!claim.identity().paymentId().equals(original.id())
                    || !claim.amount().equals(original.amount())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            String id = ids.generate();
            String channelNo = ChannelOrderNumber.refund(
                    claim.identity().channel(),
                    clock,
                    DigestUtils.sha256("refund/" + id).substring(0, 32));
            var amount = PaymentAmounts.cnyAmount(command.amountMinor(), command.currency());
            var prepared = new PreparedChannelRefund(
                    claim.identity(), id, channelNo, amount, claim.amount(), claim.channelTransactionNo());
            var refund = RefundOrder.init(id, command.refundRequestId(), command.paymentId(), amount, channelNo);
            var execution = new ChannelRefundExecution(
                    command.refundAllocationId(),
                    command.orderId(),
                    command.payeeMerchantId(),
                    refund,
                    prepared,
                    LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS),
                    claim.succeededAt(),
                    null,
                    null,
                    null);
            executions.insert(execution);
            recovery.register(execution);
            return execution.snapshot();
        });
    }

    public ChannelRefundExecutionDTO detail(String allocationId) {
        authorize();
        DomainChecks.id(allocationId);
        return executions
                .byAllocation(allocationId)
                .orElseThrow(() -> new CommonException(NOT_FOUND))
                .snapshot();
    }

    private void authorize() {
        var actor = actors.current();
        if (!acquireService.equals(actor.serviceId()) || !actor.permissions().contains(SCOPE)) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
    }
}
