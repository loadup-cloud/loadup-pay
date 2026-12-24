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
package io.github.loadup.payment.channel.wechat;

import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.channel.api.spi.ChannelProvider;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelPaymentRecovery;
import io.github.loadup.payment.execution.model.ChannelPaymentRequest;
import io.github.loadup.payment.execution.model.ChannelPaymentSubmission;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.ChannelPaymentValidation;
import io.github.loadup.payment.execution.model.PaymentObservation;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import io.github.loadup.payment.execution.model.RefundObservation;
import java.util.function.Consumer;

/** Independent WeChat strategy; unsupported capabilities never fall back to another channel. */
public final class WechatChannelProvider implements ChannelProvider {
    private final WechatSubmitAdapter submissions;
    private final WechatPaymentAdapter payments;
    private final WechatRefundAdapter refunds;
    private final WechatCodepayAdapter codepay;

    public WechatChannelProvider(
            WechatSubmitAdapter submissions,
            WechatPaymentAdapter payments,
            WechatRefundAdapter refunds,
            WechatCodepayAdapter codepay) {
        this.submissions = submissions;
        this.payments = payments;
        this.refunds = refunds;
        this.codepay = codepay;
    }

    @Override
    public PaymentBrand channel() {
        return PaymentBrand.WECHAT;
    }

    @Override
    public void validate(ChannelExecutionContext context, ChannelPaymentValidation request) {
        if (request != null && request.method() == PaymentMethod.PAYMENT_CODE) {
            codepay.validate(context, request);
        } else {
            submissions.validate(context, request);
        }
    }

    @Override
    public ChannelPaymentSubmission submit(ChannelExecutionContext context, ChannelPaymentRequest request) {
        return request != null && request.payment().method() == PaymentMethod.PAYMENT_CODE
                ? codepay.submit(context, request)
                : submissions.submit(context, request);
    }

    @Override
    public PaymentObservation query(ChannelExecutionContext context, ChannelPaymentTarget target) {
        return payments.query(context, target);
    }

    @Override
    public ChannelPaymentSubmission recover(ChannelExecutionContext context, ChannelPaymentRecovery request) {
        return payments.recover(context, request);
    }

    @Override
    public PaymentObservation close(
            ChannelExecutionContext context, ChannelPaymentTarget target, Consumer<PaymentObservation> beforeClose) {
        if (target != null && target.method() == PaymentMethod.PAYMENT_CODE) {
            return payments.reverse(context, target, beforeClose, codepay.canReverse(context));
        }
        return payments.close(context, target);
    }

    @Override
    public boolean canRefund(PreparedChannelRefund refund) {
        return refunds.canRefund(refund);
    }

    @Override
    public RefundObservation submitRefund(ChannelExecutionContext context, PreparedChannelRefund refund) {
        return refunds.submit(context, refund);
    }

    @Override
    public RefundObservation recoverRefund(ChannelExecutionContext context, PreparedChannelRefund refund) {
        return refunds.recover(context, refund);
    }

    @Override
    public RefundObservation queryRefund(ChannelExecutionContext context, PreparedChannelRefund refund) {
        return refunds.query(context, refund);
    }
}
