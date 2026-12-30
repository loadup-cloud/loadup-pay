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
package io.github.loadup.acquire.infrastructure.repository;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.CONCURRENT_UPDATE;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.NOT_FOUND;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.acquire.app.port.AcquireWriteConflictException;
import io.github.loadup.acquire.app.port.RefundBusinessStore;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.time.BusinessTime;
import io.github.loadup.components.database.jdbc.JdbcInsert;
import io.github.loadup.contracts.event.payment.ChannelRefundExecutionDTO;
import io.github.loadup.contracts.event.payment.OrderRefundSummaryEventDTO;
import io.github.loadup.contracts.event.payment.PaymentFinancialEvidence;
import io.github.loadup.contracts.event.payment.RefundRequestSnapshotDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.contracts.payment.PaymentState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RefundBusinessStoreImpl implements RefundBusinessStore {
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public RefundBusinessStoreImpl(NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public boolean initializeSummary(String orderId) {
        return JdbcInsert.ifAbsent(
                        jdbc,
                        "pk_acquire_order_refund_summary",
                        """
                INSERT INTO acquire_order_refund_summary (order_id, created_at, updated_at)
                VALUES (:order, :now, :now)
                """,
                        new MapSqlParameterSource("order", orderId).addValue("now", LocalDateTime.now(clock)))
                == 1;
    }

    @Override
    public void registerCollection(PaymentFinancialEvidence payment) {
        if (payment.state() != PaymentState.SUCCEEDED) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var args = new MapSqlParameterSource()
                .addValue("payment", payment.paymentId())
                .addValue("order", payment.orderId())
                .addValue("amount", payment.amountMinor())
                .addValue("now", LocalDateTime.now(clock))
                .addValue("paidAt", local(payment.succeededAt()))
                .addValue("evidence", JsonUtil.toJson(payment));
        if (JdbcInsert.ifAbsent(jdbc, "pk_acquire_payment_refund_capacity", """
                INSERT INTO acquire_payment_refund_capacity
                    (payment_id, order_id, payment_amount_minor, paid_at, payment_evidence, created_at, updated_at)
                VALUES (:payment, :order, :amount, :paidAt, :evidence, :now, :now)
                """, args) == 0) {
            if (!matchesCollection(payment)) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
        }
    }

    @Override
    public void reconcileCollection(PaymentFinancialEvidence payment) {
        if (matchesCollection(payment)) {
            return;
        }
        // A missing row with prior allocations cannot safely be rebuilt with zero usage.
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM acquire_refund_allocation_plan WHERE payment_id = :payment)
                """, Map.of("payment", payment.paymentId()), Boolean.class))) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        registerCollection(payment);
    }

    private boolean matchesCollection(PaymentFinancialEvidence payment) {
        var existing = findCapacity(payment.paymentId());
        if (existing.isEmpty()) {
            return false;
        }
        if (!existing.get().payment().sameCollection(payment)) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return true;
    }

    @Override
    public Optional<Request> byMerchantNumber(String merchantId, String merchantRefundNo) {
        return jdbc.query("""
                SELECT * FROM acquire_refund_request WHERE payee_merchant_id = :merchant AND merchant_refund_no = :number
                """, Map.of("merchant", merchantId, "number", merchantRefundNo), this::requestRow).stream()
                .findFirst();
    }

    @Override
    public Request request(String id) {
        return jdbc
                .query("SELECT * FROM acquire_refund_request WHERE id = :id", Map.of("id", id), this::requestRow)
                .stream()
                .findFirst()
                .orElseThrow(() -> new CommonException(NOT_FOUND));
    }

    @Override
    public Allocation allocation(String id) {
        return jdbc
                .query(
                        "SELECT * FROM acquire_refund_allocation_plan WHERE id = :id",
                        Map.of("id", id),
                        this::allocationRow)
                .stream()
                .findFirst()
                .orElseThrow(() -> new CommonException(NOT_FOUND));
    }

    @Override
    public boolean blocked(String allocationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT a.sequence_no > 1 AND NOT EXISTS (
                    SELECT 1 FROM acquire_refund_allocation_plan p
                    WHERE p.refund_request_id = a.refund_request_id AND p.sequence_no = a.sequence_no - 1
                      AND p.state IN ('SUCCEEDED', 'FAILED'))
                FROM acquire_refund_allocation_plan a WHERE a.id = :id
                """, Map.of("id", allocationId), Boolean.class));
    }

    @Override
    public Optional<Allocation> successor(String allocationId) {
        return jdbc.query("""
                SELECT n.* FROM acquire_refund_allocation_plan n
                WHERE (n.refund_request_id, n.sequence_no) = (
                    SELECT refund_request_id, sequence_no + 1 FROM acquire_refund_allocation_plan WHERE id = :id)
                """, Map.of("id", allocationId), this::allocationRow).stream()
                .findFirst();
    }

    @Override
    public List<Allocation> failedAllocations(String requestId) {
        return jdbc.query("""
                SELECT * FROM acquire_refund_allocation_plan
                WHERE refund_request_id = :id AND state = 'FAILED' ORDER BY sequence_no
                """, Map.of("id", requestId), this::allocationRow);
    }

    @Override
    public boolean hasCompensation(String requestId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM acquire_refund_request WHERE compensates_request_id = :id)
                """, Map.of("id", requestId), Boolean.class));
    }

    @Override
    public Optional<Capacity> findCapacity(String paymentId) {
        return jdbc.query("""
                SELECT payment_id, order_id, payment_amount_minor, paid_at, payment_evidence, refunded_minor, reserved_minor, row_version
                FROM acquire_payment_refund_capacity WHERE payment_id = :payment
                """, Map.of("payment", paymentId), this::capacityRow).stream()
                .findFirst();
    }

    @Override
    public List<Capacity> capacities(String orderId) {
        var capacities = jdbc.query("""
                SELECT payment_id, order_id, payment_amount_minor, paid_at, payment_evidence, refunded_minor, reserved_minor, row_version
                FROM acquire_payment_refund_capacity
                WHERE order_id = :order ORDER BY paid_at, payment_id FOR UPDATE
                """, Map.of("order", orderId), this::capacityRow);
        // Count and value alone cannot detect a substituted payment of the same amount.
        var unmatched = new HashMap<String, PaymentFinancialEvidence>();
        capacities.forEach(c -> unmatched.put(c.payment().paymentId(), c.payment()));
        jdbc.query("""
                SELECT id, payment_id, amount_minor, currency, payment_source_version
                FROM acquire_order_payment_allocation WHERE order_id = :order AND state = 'CONSUMED'
                """, Map.of("order", orderId), row -> {
            var proof = unmatched.remove(row.getString("payment_id"));
            if (proof != null
                    && (!proof.allocationId().equals(row.getString("id"))
                            || proof.amountMinor() != row.getLong("amount_minor")
                            || !proof.currency().equals(row.getString("currency"))
                            || proof.paymentVersion() != row.getLong("payment_source_version"))) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
        });
        if (!unmatched.isEmpty()) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return capacities;
    }

    private Capacity capacityRow(ResultSet row, int index) throws SQLException {
        var payment = JsonUtil.fromJson(row.getString("payment_evidence"), PaymentFinancialEvidence.class);
        if (payment == null
                || payment.state() != PaymentState.SUCCEEDED
                || !payment.paymentId().equals(row.getString("payment_id"))
                || !payment.orderId().equals(row.getString("order_id"))
                || payment.amountMinor() != row.getLong("payment_amount_minor")
                || !local(payment.succeededAt()).equals(row.getObject("paid_at", LocalDateTime.class))) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return new Capacity(
                payment, row.getLong("refunded_minor"), row.getLong("reserved_minor"), row.getLong("row_version"));
    }

    @Override
    public OrderRefundSummaryEventDTO summary(RefundRequestSnapshotDTO request) {
        return jdbc.queryForObject(
                """
                SELECT refunded_minor, reserved_minor, row_version
                FROM acquire_order_refund_summary WHERE order_id = :order
                """,
                Map.of("order", request.orderId()),
                (row, n) -> new OrderRefundSummaryEventDTO(
                        request.orderId(),
                        request.payeeMerchantId(),
                        request.currency(),
                        row.getLong("refunded_minor"),
                        row.getLong("reserved_minor"),
                        row.getLong("row_version")));
    }

    @Override
    public void insert(Request request, List<Allocation> allocations) {
        var snapshot = request.snapshot();
        long remaining = snapshot.amountMinor();
        for (var allocation : allocations) {
            if (!snapshot.refundRequestId().equals(allocation.refundRequestId())
                    || allocation.amountMinor() <= 0
                    || allocation.amountMinor() > remaining) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            remaining -= allocation.amountMinor();
        }
        if (remaining != 0) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        var now = LocalDateTime.now(clock);
        var params = new MapSqlParameterSource()
                .addValue("now", now)
                .addValue("id", snapshot.refundRequestId())
                .addValue("order", snapshot.orderId())
                .addValue("merchant", snapshot.payeeMerchantId())
                .addValue("number", snapshot.merchantRefundNo())
                .addValue("amount", snapshot.amountMinor())
                .addValue("currency", snapshot.currency())
                .addValue("reason", request.reasonCode())
                .addValue("applicant", request.applicant())
                .addValue("digest", request.digest())
                .addValue("parent", request.compensatesRequestId())
                .addValue("created", local(snapshot.refundCreatedAt()));
        if (JdbcInsert.ifAbsent(jdbc, "uk_acquire_refund_request_merchant_no", """
                INSERT INTO acquire_refund_request (id, order_id, payee_merchant_id, merchant_refund_no, amount_minor,
                    currency, reason_code, applicant, request_digest, compensates_request_id, state, created_at, updated_at,
                    store_id, store_code, store_name, merchant_code, merchant_name, routing_profile_ref)
                SELECT :id, :order, :merchant, :number, :amount, :currency, :reason, :applicant, :digest, :parent,
                    'INIT', :created, :now,
                    store_id, store_code, store_name, merchant_code, merchant_name, routing_profile_ref
                FROM acquire_order WHERE id=:order AND payee_merchant_id=:merchant
                """, params) != 1) {
            throw new AcquireWriteConflictException("Refund number already registered");
        }
        initializeSummary(snapshot.orderId());
        int sequence = 0;
        for (var allocation : allocations) {
            var args = new MapSqlParameterSource()
                    .addValue("now", now)
                    .addValue("order", snapshot.orderId())
                    .addValue("id", allocation.id())
                    .addValue("request", allocation.refundRequestId())
                    .addValue("payment", allocation.paymentId())
                    .addValue("amount", allocation.amountMinor())
                    .addValue("sequence", ++sequence)
                    .addValue("created", local(allocation.createdAt()));
            requireOne(jdbc.update("""
                    UPDATE acquire_payment_refund_capacity SET reserved_minor = reserved_minor + :amount,
                        row_version = row_version + 1, updated_at = :now
                    WHERE payment_id = :payment AND order_id = :order
                        AND :amount <= payment_amount_minor - refunded_minor - reserved_minor
                    """, args));
            requireOne(jdbc.update("""
                    INSERT INTO acquire_refund_allocation_plan
                        (id, refund_request_id, payment_id, sequence_no, amount_minor, state, created_at, updated_at)
                    VALUES (:id, :request, :payment, :sequence, :amount, 'INIT', :created, :now)
                    """, args));
        }
        moveSummary(snapshot.orderId(), snapshot.amountMinor(), 0, now);
    }

    @Override
    public Optional<Capacity> apply(
            Allocation before, ChannelRefundExecutionDTO result, RefundRequestSnapshotDTO next) {
        var now = LocalDateTime.now(clock);
        var args = new MapSqlParameterSource()
                .addValue("updated", now)
                .addValue("order", next.orderId())
                .addValue("request", next.refundRequestId())
                .addValue("id", before.id())
                .addValue("payment", before.paymentId())
                .addValue("expected", before.version())
                .addValue("version", before.version() + 1)
                .addValue("state", result.state().name())
                .addValue("execution", result.executionId())
                .addValue("executionVersion", result.version())
                .addValue("evidence", result.evidenceId())
                .addValue("succeededAt", local(result.succeededAt()));
        requireOne(jdbc.update("""
                UPDATE acquire_refund_allocation_plan SET state = :state, row_version = :version,
                    execution_id = :execution, execution_version = :executionVersion,
                    evidence_id = :evidence, succeeded_at = :succeededAt, updated_at = :updated
                WHERE id = :id AND refund_request_id = :request AND payment_id = :payment AND row_version = :expected
                """, args));
        Optional<Capacity> balance = Optional.empty();
        if (result.state() == RefundState.SUCCEEDED || result.state() == RefundState.FAILED) {
            long success = result.state() == RefundState.SUCCEEDED ? before.amountMinor() : 0;
            args.addValue("release", before.amountMinor()).addValue("success", success);
            String update = """
                    UPDATE acquire_payment_refund_capacity SET reserved_minor = reserved_minor - :release,
                        refunded_minor = refunded_minor + :success, row_version = row_version + 1, updated_at = :updated
                    WHERE payment_id = :payment AND order_id = :order AND reserved_minor >= :release
                    """;
            if (result.state() == RefundState.SUCCEEDED) {
                var rows = jdbc.query(
                        update
                                + " RETURNING payment_id, order_id, payment_amount_minor, paid_at, payment_evidence, refunded_minor, reserved_minor, row_version",
                        args,
                        this::capacityRow);
                requireOne(rows.size());
                balance = Optional.of(rows.getFirst());
            } else {
                requireOne(jdbc.update(update, args));
            }
            moveSummary(next.orderId(), -before.amountMinor(), success, now);
        }
        args.addValue("requestState", next.state())
                .addValue("succeeded", next.succeededMinor())
                .addValue("failed", next.failedMinor())
                .addValue("unknown", next.unknownCount())
                .addValue("requestVersion", next.sourceVersion())
                .addValue("expectedRequestVersion", next.sourceVersion() - 1);
        requireOne(jdbc.update("""
                UPDATE acquire_refund_request SET state = :requestState, succeeded_minor = :succeeded,
                    failed_minor = :failed, unknown_count = :unknown, row_version = :requestVersion, updated_at = :updated
                WHERE id = :request AND order_id = :order AND row_version = :expectedRequestVersion
                """, args));
        return balance;
    }

    private void moveSummary(String orderId, long reservedDelta, long refundedDelta, LocalDateTime now) {
        requireOne(jdbc.update(
                """
                UPDATE acquire_order_refund_summary SET reserved_minor = reserved_minor + :reserve,
                    refunded_minor = refunded_minor + :refund, row_version = row_version + 1, updated_at = :updated
                WHERE order_id = :order AND reserved_minor + :reserve >= 0
                """,
                new MapSqlParameterSource()
                        .addValue("reserve", reservedDelta)
                        .addValue("refund", refundedDelta)
                        .addValue("order", orderId)
                        .addValue("updated", now)));
    }

    private Request requestRow(ResultSet row, int index) throws SQLException {
        return new Request(
                new RefundRequestSnapshotDTO(
                        row.getString("id"),
                        row.getString("order_id"),
                        row.getString("payee_merchant_id"),
                        row.getString("merchant_refund_no"),
                        row.getLong("amount_minor"),
                        row.getString("currency"),
                        row.getString("state"),
                        row.getLong("succeeded_minor"),
                        row.getLong("failed_minor"),
                        row.getInt("unknown_count"),
                        time(row, "created_at"),
                        row.getLong("row_version")),
                row.getString("reason_code"),
                row.getString("applicant"),
                row.getString("request_digest"),
                row.getString("compensates_request_id"));
    }

    private Allocation allocationRow(ResultSet row, int index) throws SQLException {
        return new Allocation(
                row.getString("id"),
                row.getString("refund_request_id"),
                row.getString("payment_id"),
                row.getLong("amount_minor"),
                RefundState.valueOf(row.getString("state")),
                row.getLong("row_version"),
                row.getString("execution_id"),
                row.getLong("execution_version"),
                row.getString("evidence_id"),
                time(row, "created_at"),
                time(row, "succeeded_at"));
    }

    private static LocalDateTime local(OffsetDateTime value) {
        return value == null
                ? null
                : value.atZoneSameInstant(BusinessTime.zone()).toLocalDateTime();
    }

    private static OffsetDateTime time(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : BusinessTime.external(value);
    }

    private static void requireOne(int updated) {
        if (updated != 1) {
            throw new CommonException(CONCURRENT_UPDATE);
        }
    }
}
