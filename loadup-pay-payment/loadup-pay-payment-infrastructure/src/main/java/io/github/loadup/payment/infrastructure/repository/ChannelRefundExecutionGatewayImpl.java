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
package io.github.loadup.payment.infrastructure.repository;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.NOT_FOUND;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.payment.app.port.PaymentWriteConflictException;
import io.github.loadup.payment.domain.gateway.ChannelRefundExecutionGateway;
import io.github.loadup.payment.domain.gateway.RefundCallbackTargetGateway;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.RefundOrder;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ChannelRefundExecutionGatewayImpl implements ChannelRefundExecutionGateway, RefundCallbackTargetGateway {
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public ChannelRefundExecutionGatewayImpl(NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Optional<ChannelRefundExecution> find(String id) {
        return jdbc.query("SELECT * FROM payment_refund_order WHERE id = :id", Map.of("id", id), this::row).stream()
                .findFirst();
    }

    @Override
    public Optional<ChannelRefundExecution> byAllocation(String id) {
        return jdbc
                .query("SELECT * FROM payment_refund_order WHERE allocation_id = :id", Map.of("id", id), this::row)
                .stream()
                .findFirst();
    }

    @Override
    public ChannelRefundExecution lock(String id) {
        return jdbc
                .query("SELECT * FROM payment_refund_order WHERE id = :id FOR UPDATE", Map.of("id", id), this::row)
                .stream()
                .findFirst()
                .orElseThrow(() -> new CommonException(NOT_FOUND));
    }

    @Override
    public Optional<PreparedChannelRefund> find(String revision, String orderNo, String refundNo) {
        return jdbc
                .query("""
                SELECT * FROM payment_refund_order WHERE binding_revision_id = :revision
                    AND original_channel_request_no = :orderNumber AND channel_refund_no = :refundNumber
                    AND submission_started_at IS NOT NULL
                """, Map.of("revision", revision, "orderNumber", orderNo, "refundNumber", refundNo), this::row)
                .stream()
                .findFirst()
                .map(ChannelRefundExecution::prepared);
    }

    @Override
    public void insert(ChannelRefundExecution execution) {
        var refund = execution.refund();
        var original = execution.prepared().original();
        var args = new MapSqlParameterSource()
                .addValue("id", refund.id())
                .addValue("allocation", execution.allocationId())
                .addValue("request", refund.refundRequestId())
                .addValue("orderId", execution.orderId())
                .addValue("merchant", execution.payeeMerchantId())
                .addValue("payment", refund.paymentId())
                .addValue("attempt", original.attemptId())
                .addValue("binding", original.bindingRevisionId())
                .addValue("channel", original.channel().name())
                .addValue("scope", original.accountScopeHash())
                .addValue("originalNumber", original.channelRequestNo())
                .addValue("originalTransaction", execution.prepared().originalChannelTransactionNo())
                .addValue("originalTime", execution.originalSucceededAt())
                .addValue(
                        "originalAmount", execution.prepared().originalAmount().getCent())
                .addValue("refundNo", refund.channelRefundNo())
                .addValue("amount", refund.amount().getCent())
                .addValue("currency", refund.amount().getCurrencyValue())
                .addValue("created", execution.createdAt());
        if (JdbcInsert.ifAbsent(jdbc, "uk_payment_refund_order_channel_refund_allocation", """
                INSERT INTO payment_refund_order (id, created_at, updated_at, allocation_id, refund_request_id,
                    order_id, payee_merchant_id, payment_id, original_attempt_id, binding_revision_id, channel,
                    account_scope_hash, original_channel_request_no, original_channel_transaction_no,
                    original_succeeded_at, original_amount_minor, channel_refund_no, amount_minor, currency, state,
                    store_id, store_code, store_name, merchant_code, merchant_name, routing_profile_ref)
                SELECT :id, :created, :created, :allocation, :request, :orderId, :merchant, :payment, :attempt,
                    :binding, :channel, :scope, :originalNumber, :originalTransaction, :originalTime, :originalAmount,
                    :refundNo, :amount, :currency, 'INIT',
                    store_id, store_code, store_name, merchant_code, merchant_name, routing_profile_ref
                FROM payment_order WHERE id=:payment AND order_id=:orderId AND payee_merchant_id=:merchant
                """, args) != 1) {
            throw new PaymentWriteConflictException("Refund allocation already registered");
        }
    }

    @Override
    public void update(
            ChannelRefundExecution current,
            RefundOrder next,
            LocalDateTime startedAt,
            String channelTransactionNo,
            LocalDateTime succeededAt) {
        var now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        var args = new MapSqlParameterSource()
                .addValue("id", next.id())
                .addValue("expected", current.refund().version())
                .addValue("version", next.version())
                .addValue("state", next.state().name())
                .addValue("evidence", next.terminalEvidenceId())
                .addValue("transaction", channelTransactionNo)
                .addValue("succeededAt", succeededAt)
                .addValue("startedAt", startedAt)
                .addValue("updated", now)
                .addValue("unknown", next.state() == RefundState.UNKNOWN ? now : null);
        if (jdbc.update("""
                UPDATE payment_refund_order SET state = :state, row_version = :version, updated_at = :updated,
                    terminal_evidence_id = :evidence, channel_refund_transaction_no = :transaction,
                    succeeded_at = :succeededAt, submission_started_at = :startedAt,
                    first_unknown_at = COALESCE(first_unknown_at, :unknown)
                WHERE id = :id AND row_version = :expected
                """, args) != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }

    private ChannelRefundExecution row(ResultSet row, int index) throws SQLException {
        var identity = new ChannelPaymentIdentity(
                row.getString("payment_id"),
                row.getString("original_attempt_id"),
                PaymentBrand.valueOf(row.getString("channel")),
                row.getString("binding_revision_id"),
                row.getString("account_scope_hash"),
                row.getString("original_channel_request_no"));
        String currency = row.getString("currency");
        var amount = PaymentAmounts.cnyAmount(row.getLong("amount_minor"), currency);
        var refund = new RefundOrder(
                row.getString("id"),
                row.getString("refund_request_id"),
                identity.paymentId(),
                amount,
                row.getString("channel_refund_no"),
                RefundState.valueOf(row.getString("state")),
                row.getString("terminal_evidence_id"),
                row.getLong("row_version"));
        var prepared = new PreparedChannelRefund(
                identity,
                refund.id(),
                refund.channelRefundNo(),
                amount,
                PaymentAmounts.cnyAmount(row.getLong("original_amount_minor"), currency),
                row.getString("original_channel_transaction_no"));
        return new ChannelRefundExecution(
                row.getString("allocation_id"),
                row.getString("order_id"),
                row.getString("payee_merchant_id"),
                refund,
                prepared,
                row.getObject("created_at", LocalDateTime.class),
                row.getObject("original_succeeded_at", LocalDateTime.class),
                row.getObject("submission_started_at", LocalDateTime.class),
                row.getString("channel_refund_transaction_no"),
                row.getObject("succeeded_at", LocalDateTime.class));
    }
}
