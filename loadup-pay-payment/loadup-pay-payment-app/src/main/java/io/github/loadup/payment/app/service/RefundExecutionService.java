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

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.INVALID_STATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.OUTCOME_UNKNOWN;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.UNSUPPORTED_CAPABILITY;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.PaymentChannelGateway;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.RefundReceiptDisposition;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.RefundObservation;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class RefundExecutionService {
    private final ObjectProvider<PaymentChannelGateway> channels;
    private final ChannelRefundExecutionGateway executions;
    private final RefundResultService results;
    private final PaymentAcceptanceTransactions transactions;
    private final RefundExecutionEvents events;
    private final Clock clock;

    public RefundExecutionService(
            ObjectProvider<PaymentChannelGateway> channels,
            ChannelRefundExecutionGateway executions,
            RefundResultService results,
            PaymentAcceptanceTransactions transactions,
            RefundExecutionEvents events,
            Clock clock) {
        this.channels = channels;
        this.executions = executions;
        this.results = results;
        this.transactions = transactions;
        this.events = events;
        this.clock = clock;
    }

    public void progress(String executionId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CommonException(INVALID_STATE);
        }
        var channel = channels.getIfAvailable();
        if (channel == null) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        var work = transactions.writeLocal(() -> prepare(executionId, channel));
        if (work.isEmpty()) {
            return;
        }
        var execution = work.get().execution();
        boolean first = execution.refund().state() == RefundState.INIT;
        final RefundObservation observation;
        try {
            observation = transactions.guarded(() -> first
                    ? channel.submitRefund(execution.prepared())
                    : work.get().queryOnly()
                            ? channel.queryRefund(execution.prepared())
                            : channel.recoverRefund(execution.prepared()));
        } catch (RuntimeException unavailable) {
            results.uncertain(executionId);
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        boolean validSource = observation != null
                && (first
                        ? observation.source() == RefundObservation.Source.SUBMIT_RESPONSE
                        : observation.source() == RefundObservation.Source.QUERY_RESPONSE
                                || !work.get().queryOnly()
                                        && observation.source() == RefundObservation.Source.SUBMIT_RESPONSE
                                        && (observation.kind() == ChannelRefundOutcome.Kind.ACCEPTED
                                                || observation.kind() == ChannelRefundOutcome.Kind.UNKNOWN));
        if (!validSource || !observation.refundId().equals(executionId)) {
            results.uncertain(executionId);
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        if (results.record(observation).disposition() == RefundReceiptDisposition.CONFLICT) {
            throw new CommonException(OUTCOME_UNKNOWN);
        }
    }

    private record Work(ChannelRefundExecution execution, boolean queryOnly) {
        @Override
        public String toString() {
            return ToStringAsJson.reflectionToString(this);
        }
    }

    private Optional<Work> prepare(String id, PaymentChannelGateway channel) {
        var execution = executions.lock(id);
        var refund = execution.refund();
        if (refund.terminal()) {
            return Optional.empty();
        }
        if (!channel.canRefund(execution.prepared())) {
            throw new CommonException(UNSUPPORTED_CAPABILITY);
        }
        if (refund.state() == RefundState.INIT) {
            var next = refund.beginSubmission();
            executions.update(execution, next, LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS), null, null);
            events.publish(execution.snapshot(next, null));
        }
        return Optional.of(
                new Work(execution, refund.state() != RefundState.INIT && results.requiresQueryOnly(execution)));
    }
}
