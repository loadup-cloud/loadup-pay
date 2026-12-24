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

import static io.github.loadup.payment.domain.model.RefundReceiptDisposition.CONFLICT;
import static io.github.loadup.payment.domain.model.RefundReceiptDisposition.IGNORED;
import static io.github.loadup.payment.execution.model.RefundObservation.Source.CALLBACK;
import static io.github.loadup.payment.execution.model.RefundObservation.Source.QUERY_RESPONSE;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.payment.app.model.RefundResultApplication;
import io.github.loadup.payment.domain.gateway.RefundResultGateway;
import io.github.loadup.payment.domain.model.ChannelRefundExecution;
import io.github.loadup.payment.domain.model.RefundChannelReceipt;
import io.github.loadup.payment.domain.model.RefundResultAnomaly;
import io.github.loadup.payment.execution.model.ChannelRefundOutcome;
import io.github.loadup.payment.execution.model.RefundObservation;
import io.github.loadup.payment.execution.model.VerifiedChannelRefundNotification;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Called only under the original refund execution lock. The unique (refund, source, key) receipt
 * preserves the first verified signal of each type independently of notification IDs and retries.
 * A query may establish success alone. Releasing a hold requires matching CLOSED evidence.
 */
final class WechatRefundEvidence {
    private static final String NOTICE = "wechat-notice-v1:";
    private static final String CLOSED_QUERY = "wechat-closed-query-v1";
    private static final String REFERENCE = "wechat-refund-reference-v1";
    private static final String SUBMIT_SUCCESS = "wechat-refund-paid-v1";
    private static final String BLOCK = "wechat-refund-conflict-v1";
    private static final Set<String> KEYS = Set.of(
            NOTICE + "SUCCESS", NOTICE + "CLOSED", NOTICE + "ABNORMAL", CLOSED_QUERY, REFERENCE, SUBMIT_SUCCESS, BLOCK);
    private final RefundResultGateway results;
    private final IdGenerator ids;

    WechatRefundEvidence(RefundResultGateway results, IdGenerator ids) {
        this.results = results;
        this.ids = ids;
    }

    boolean remember(
            ChannelRefundExecution execution,
            VerifiedChannelRefundNotification notice,
            String payload,
            LocalDateTime now) {
        var refund = execution.refund();
        String id = refund.id();
        String status = notice.channelStatus();
        String reference = DigestUtils.sha256(notice.channelRefundTransactionNo());
        var signals = signals(id);
        if (signals.has(BLOCK)) {
            return false;
        }
        if (signals.differentReference(reference)
                || execution.channelRefundTransactionNo() != null
                        && !execution.channelRefundTransactionNo().equals(notice.channelRefundTransactionNo())
                || "SUCCESS".equals(status) && (signals.has(NOTICE + "CLOSED") || refund.state() == RefundState.FAILED)
                || "CLOSED".equals(status) && (signals.success() || refund.state() == RefundState.SUCCEEDED)) {
            conflict(id, CALLBACK, reference, notice.sourceDigest(), payload, now);
            return false;
        }
        String key = NOTICE + status;
        if (!signals.has(key)) {
            var receipt = new RefundChannelReceipt(
                    ids.generate(),
                    id,
                    CALLBACK,
                    key,
                    reference,
                    notice.sourceDigest(),
                    payload,
                    IGNORED,
                    "WECHAT_VERIFIED_NOTICE",
                    now);
            results.insertReceipt(receipt);
            if ("SUCCESS".equals(status) && signals.has(CLOSED_QUERY)) {
                results.recordAnomaly(new RefundResultAnomaly(
                        ids.generate(),
                        id,
                        receipt.id(),
                        "WECHAT_SUCCESS_AFTER_CLOSED_QUERY",
                        reference,
                        payload,
                        now));
            }
        }
        return true;
    }

    Optional<RefundResultApplication> check(RefundObservation observation, String payload, LocalDateTime now) {
        String id = observation.refundId();
        var signals = signals(id);
        if (signals.has(BLOCK)) {
            return Optional.of(new RefundResultApplication(
                    CONFLICT, signals.byKey().get(BLOCK).id()));
        }
        boolean failed = observation.kind() == ChannelRefundOutcome.Kind.FAILED_WITH_NO_REFUND;
        String number = observation.channelRefundTransactionNo();
        if (!failed && observation.kind() != ChannelRefundOutcome.Kind.SUCCEEDED) {
            if (number != null) {
                String reference = DigestUtils.sha256(number);
                boolean success = observation.wechatSubmitSuccess();
                if (signals.differentReference(reference) || success && signals.has(NOTICE + "CLOSED")) {
                    return Optional.of(
                            conflict(id, observation.source(), reference, observation.sourceDigest(), payload, now));
                }
                String key = success ? SUBMIT_SUCCESS : REFERENCE;
                if (!signals.has(key)) {
                    var receipt = new RefundChannelReceipt(
                            ids.generate(),
                            id,
                            observation.source(),
                            key,
                            reference,
                            observation.sourceDigest(),
                            payload,
                            IGNORED,
                            "WECHAT_REFUND_REFERENCE",
                            now);
                    results.insertReceipt(receipt);
                    if (success && signals.has(CLOSED_QUERY)) {
                        results.recordAnomaly(new RefundResultAnomaly(
                                ids.generate(),
                                id,
                                receipt.id(),
                                "WECHAT_SUCCESS_AFTER_CLOSED_QUERY",
                                reference,
                                payload,
                                now));
                    }
                }
            }
            return Optional.empty();
        }
        String reference = number == null ? observation.sourceDigest() : DigestUtils.sha256(number);
        if (number == null || signals.differentReference(reference) || !failed && signals.has(NOTICE + "CLOSED")) {
            return Optional.of(conflict(id, observation.source(), reference, observation.sourceDigest(), payload, now));
        }
        if (failed && !signals.has(NOTICE + "CLOSED")) {
            // Keep this separate from the final receipt: the exact same query can become actionable
            // after an authenticated close arrives, including after a process restart.
            var pending = Optional.ofNullable(signals.byKey().get(CLOSED_QUERY)).orElseGet(() -> {
                var receipt = new RefundChannelReceipt(
                        ids.generate(),
                        id,
                        QUERY_RESPONSE,
                        CLOSED_QUERY,
                        reference,
                        observation.sourceDigest(),
                        payload,
                        IGNORED,
                        "WECHAT_AWAIT_CLOSED_NOTICE",
                        now);
                results.insertReceipt(receipt);
                return receipt;
            });
            if (signals.success()) {
                if (!signals.has(CLOSED_QUERY)) {
                    results.recordAnomaly(new RefundResultAnomaly(
                            ids.generate(),
                            id,
                            pending.id(),
                            "WECHAT_CLOSED_AFTER_SUCCESS_NOTICE",
                            reference,
                            payload,
                            now));
                }
                return Optional.of(new RefundResultApplication(CONFLICT, pending.id()));
            }
            return Optional.of(new RefundResultApplication(IGNORED, pending.id()));
        }
        return Optional.empty();
    }

    private RefundResultApplication conflict(
            String id,
            RefundObservation.Source origin,
            String reference,
            String source,
            String payload,
            LocalDateTime now) {
        String reason = "WECHAT_REFUND_EVIDENCE_CONFLICT";
        var receipt = new RefundChannelReceipt(
                ids.generate(), id, origin, BLOCK, reference, source, payload, CONFLICT, reason, now);
        results.insertReceipt(receipt);
        results.recordAnomaly(
                new RefundResultAnomaly(ids.generate(), id, receipt.id(), reason, reference, payload, now));
        return new RefundResultApplication(CONFLICT, receipt.id());
    }

    boolean hasEvidence(String id) {
        return !results.evidence(id, KEYS).isEmpty();
    }

    private Signals signals(String id) {
        return new Signals(results.evidence(id, KEYS).stream()
                .collect(Collectors.toUnmodifiableMap(RefundChannelReceipt::receiptKey, Function.identity())));
    }

    private record Signals(Map<String, RefundChannelReceipt> byKey) {
        boolean success() {
            return has(NOTICE + "SUCCESS") || has(SUBMIT_SUCCESS);
        }

        @Override
        public String toString() {
            return ToStringAsJson.reflectionToString(this);
        }

        boolean has(String key) {
            return byKey.containsKey(key);
        }

        boolean differentReference(String reference) {
            return byKey.values().stream().anyMatch(r -> !reference.equals(r.factsDigest()));
        }
    }
}
