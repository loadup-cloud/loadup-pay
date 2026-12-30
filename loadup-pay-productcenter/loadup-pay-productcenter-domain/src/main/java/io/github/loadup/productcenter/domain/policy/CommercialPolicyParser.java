/*
 * Copyright (C) 2026 LoadUp Cloud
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
package io.github.loadup.productcenter.domain.policy;

import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.UNSUPPORTED_POLICY;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.commercial.terms.FeeRefundPolicy;
import io.github.loadup.contracts.commercial.terms.RefundAllocationPolicy;
import io.github.loadup.contracts.commercial.terms.RefundAmountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundCountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.productcenter.domain.model.ResolvedConfiguration;
import io.github.loadup.productcenter.domain.model.TypedValue;
import io.github.loadup.productcenter.domain.model.ValueType;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parses the complete closed scalar vocabulary without transport DTOs or infrastructure
 * dependencies.
 */
public final class CommercialPolicyParser {
    private static CommonException unsupported() {
        return new CommonException(UNSUPPORTED_POLICY);
    }

    public ValidatedCommercialPolicy parse(ResolvedConfiguration configuration) {
        Map<String, TypedValue> values = configuration.values();
        try {
            Reader r = new Reader(values);
            r.exact("trade.defaultCurrency", "CNY");
            r.exact("trade.amountModel", "FIXED_TOTAL");
            r.exact("trade.completionRule", "SUCCESS_SUM_EQUALS_TOTAL");
            r.exact("fee.base", "ORDER_AMOUNT");
            r.exact("fee.confirmationTrigger", "ORDER_FULLY_PAID");
            r.exact("refund.executionMode", "SEQUENTIAL");
            r.exact("refund.lateCollectionPolicy", "MANUAL_REVIEW");
            r.exact("refund.allocationPolicy", "FIFO");
            r.exact("limit.countingBasis", "INITIATED_AT");
            long weekStart = r.integer("limit.weekStart");
            if (weekStart < 1 || weekStart > 7) {
                throw unsupported();
            }
            String policyId = r.text("limit.policyRef");
            boolean parent = r.bool("limit.parentAggregationEnabled");
            String parentRef = r.optionalText("limit.parentPolicyRef");
            if (parent && (parentRef == null || parentRef.isBlank())) {
                throw unsupported();
            }
            List<LimitPolicy.Rule> limitRules = new ArrayList<>();
            for (String window : List.of("DAY", "WEEK", "MONTH", "LIFETIME")) {
                for (String metric : List.of("AMOUNT", "PAYMENT_COUNT")) {
                    String prefix = "limit." + window + "." + metric;
                    boolean enabled = r.optionalBool(prefix + ".enabled");
                    Long threshold = r.optionalInteger(prefix + ".threshold");
                    if (enabled && threshold == null || threshold != null && threshold < 0) {
                        throw unsupported();
                    }
                    limitRules.add(new LimitPolicy.Rule(
                            LimitPolicy.Window.valueOf(window),
                            LimitPolicy.Metric.valueOf(metric),
                            enabled,
                            threshold));
                }
            }
            boolean countEnabled = r.bool("payment.maxSuccessfulPaymentsEnabled");
            Long count = r.optionalInteger("payment.maxSuccessfulPayments");
            if (countEnabled && count == null || count != null && count <= 0) {
                throw unsupported();
            }
            boolean maximumEnabled = r.bool("fee.maximumEnabled");
            Long maximum = r.optionalInteger("fee.maximumMinor");
            if (maximumEnabled && maximum == null || maximum != null && maximum < 0) {
                throw unsupported();
            }
            List<ChannelPolicy.Capability> capabilities = new ArrayList<>();
            for (PaymentBrand channel : PaymentBrand.values()) {
                for (AccessMode mode : AccessMode.values()) {
                    Set<PaymentMethod> methods = EnumSet.noneOf(PaymentMethod.class);
                    for (PaymentMethod method : PaymentMethod.values()) {
                        if (r.optionalBool(
                                "channel." + channel.name() + "." + mode.name() + "." + method.name() + ".enabled")) {
                            if (channel == PaymentBrand.UNIONPAY
                                    ? mode != AccessMode.DIRECT
                                            || method != PaymentMethod.H5 && method != PaymentMethod.QR_CODE
                                    : method == PaymentMethod.QR_CODE) {
                                throw unsupported();
                            }
                            methods.add(method);
                        }
                    }
                    if (!methods.isEmpty()) {
                        capabilities.add(new ChannelPolicy.Capability(channel, mode, methods));
                    }
                }
            }
            if ("UNNECESSARY".equals(r.text("fee.rounding"))) {
                throw unsupported();
            }
            var policy = new ValidatedCommercialPolicy(
                    new OrderPolicy(
                            r.integer("order.waitSeconds"),
                            r.integer("order.maxWaitSeconds"),
                            UnpaidOrderAction.valueOf(r.text("order.unpaidAction")),
                            r.bool("order.extensionAllowed"),
                            r.integer("order.extensionMaxSeconds"),
                            r.integer("checkout.sessionSeconds")),
                    new PaymentPolicy(
                            r.integer("payment.minAmountMinor"),
                            r.integer("payment.maxAmountMinor"),
                            countEnabled ? Math.toIntExact(count) : null,
                            r.bool("payment.allowExactRemainderBelowMin")),
                    new FeePolicy(
                            r.decimal("fee.rate"),
                            r.integer("fee.fixedMinor"),
                            RoundingMode.valueOf(r.text("fee.rounding")),
                            r.integer("fee.minimumMinor"),
                            maximumEnabled ? maximum : null,
                            FeeRefundPolicy.valueOf(r.text("fee.refundPolicy"))),
                    new RefundPolicy(
                            r.bool("refund.enabled"),
                            r.bool("refund.enabled")
                                    ? r.bool("refund.partialAllowed")
                                    : r.optionalBool("refund.partialAllowed"),
                            r.bool("refund.enabled") || values.containsKey("refund.windowSeconds")
                                    ? r.integer("refund.windowSeconds")
                                    : 1L,
                            RefundAllocationPolicy.FIFO),
                    new NotificationPolicy(
                            r.bool("notify.enabled"),
                            r.optionalText("notify.targetRef"),
                            r.optionalText("notify.signingIdentityRef"),
                            Math.toIntExact(r.integer("notify.timeoutMillis")),
                            r.integer("notify.retryInitialSeconds"),
                            r.decimal("notify.retryMultiplier"),
                            r.integer("notify.retryMaximumSeconds"),
                            Math.toIntExact(r.integer("notify.retryMaxAttempts")),
                            r.integer("notify.retryWindowSeconds")),
                    new LimitPolicy(
                            "CNY",
                            "INITIATED_AT",
                            policyId,
                            Math.toIntExact(weekStart),
                            parent,
                            parentRef,
                            RefundAmountRestorePolicy.valueOf(r.text("limit.refundAmountRestore")),
                            RefundCountRestorePolicy.valueOf(r.text("limit.refundCountRestore")),
                            limitRules),
                    new ChannelPolicy(capabilities, r.optionalText("channel.routingProfileRef")),
                    checkout(r, capabilities),
                    r.text("checkout.returnTargetCode"),
                    configuration);
            r.requireAllConsumed();
            var order = policy.order();
            var refund = policy.refund();
            if (refund.enabled()
                    && !refund.partialAllowed()
                    && !Integer.valueOf(1).equals(policy.payment().maxSuccessfulPayments())
                    && !order.unpaidAction()
                            .collectionEndsBeforeRefundExpiry(
                                    order.maxWaitSeconds(), order.extensionMaxSeconds(), refund.windowSeconds())) {
                throw unsupported();
            }
            return policy;
        } catch (IllegalArgumentException | ArithmeticException failure) {
            throw unsupported();
        }
    }

    private static CheckoutPolicy checkout(Reader r, List<ChannelPolicy.Capability> capabilities) {
        var options = new ArrayList<CheckoutPolicy.Option>();
        for (PaymentBrand brand : List.of(PaymentBrand.ALIPAY, PaymentBrand.WECHAT, PaymentBrand.UNIONPAY)) {
            for (PaymentMethod method : List.of(PaymentMethod.H5, PaymentMethod.JSAPI, PaymentMethod.QR_CODE)) {
                if (capabilities.stream()
                        .noneMatch(c -> c.channel() == brand && c.methods().contains(method))) {
                    continue;
                }
                String prefix = "checkout.option." + brand.name() + "." + method.name();
                var visible = r.get(prefix + ".visible", ValueType.BOOLEAN, true);
                Long priority = r.optionalInteger(prefix + ".priority");
                options.add(new CheckoutPolicy.Option(
                        brand,
                        method,
                        visible == null || Boolean.parseBoolean(visible.value()),
                        priority == null ? 500 : Math.toIntExact(priority)));
            }
        }
        var theme = r.optionalText("checkout.themeCode");
        return new CheckoutPolicy(
                r.optionalBool("checkout.staticQr.enabled"),
                r.optionalBool("checkout.singleOptionAutoLaunch"),
                theme == null ? "DEFAULT" : theme,
                options);
    }

    private static final class Reader {
        private final Map<String, TypedValue> values;
        private final Set<String> consumed = new HashSet<>();

        Reader(Map<String, TypedValue> values) {
            this.values = values;
        }

        private TypedValue get(String key, ValueType type, boolean optional) {
            consumed.add(key);
            TypedValue value = values.get(key);
            if (value == null && optional) {
                return null;
            }
            if (value == null || value.type() != type) {
                throw unsupported();
            }
            return value;
        }

        String text(String key) {
            return get(key, ValueType.STRING, false).value();
        }

        String optionalText(String key) {
            TypedValue value = get(key, ValueType.STRING, true);
            return value == null ? null : value.value();
        }

        long integer(String key) {
            return new BigInteger(get(key, ValueType.INTEGER, false).value()).longValueExact();
        }

        Long optionalInteger(String key) {
            TypedValue value = get(key, ValueType.INTEGER, true);
            return value == null ? null : new BigInteger(value.value()).longValueExact();
        }

        boolean bool(String key) {
            return Boolean.parseBoolean(get(key, ValueType.BOOLEAN, false).value());
        }

        boolean optionalBool(String key) {
            TypedValue value = get(key, ValueType.BOOLEAN, true);
            return value != null && Boolean.parseBoolean(value.value());
        }

        BigDecimal decimal(String key) {
            return new BigDecimal(get(key, ValueType.DECIMAL, false).value());
        }

        void exact(String key, String expected) {
            if (!expected.equals(text(key))) {
                throw unsupported();
            }
        }

        void requireAllConsumed() {
            if (!consumed.containsAll(values.keySet())) {
                throw unsupported();
            }
        }
    }
}
