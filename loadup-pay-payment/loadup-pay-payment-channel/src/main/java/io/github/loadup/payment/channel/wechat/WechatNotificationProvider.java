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

import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.INVALID_ARGUMENT;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.payment.channel.api.spi.ChannelNotificationProvider;
import io.github.loadup.payment.channel.wechat.protocol.WechatNotificationCodec;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelNotificationAcknowledgement;
import io.github.loadup.payment.execution.model.ChannelNotificationHint;
import io.github.loadup.payment.execution.model.ChannelNotificationInput;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.ChannelRefundNotificationHint;
import io.github.loadup.payment.execution.model.PreparedChannelRefund;
import io.github.loadup.payment.execution.model.VerifiedChannelNotification;
import io.github.loadup.payment.execution.model.VerifiedChannelRefundNotification;

/**
 * Native APIv3 acknowledgement. A failure HTTP status must remain non-2xx to request provider
 * retry.
 */
public final class WechatNotificationProvider implements ChannelNotificationProvider {
    private final WechatNotificationCodec codec;

    public WechatNotificationProvider(WechatNotificationCodec codec) {
        this.codec = codec;
    }

    @Override
    public PaymentBrand channel() {
        return PaymentBrand.WECHAT;
    }

    @Override
    public ChannelNotificationHint identify(ChannelExecutionContext context, ChannelNotificationInput input) {
        if (context == null || context.binding().channel() != channel()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return codec.identify(context, input);
    }

    @Override
    public VerifiedChannelNotification verify(
            ChannelExecutionContext context, ChannelPaymentTarget target, ChannelNotificationInput input) {
        return codec.verify(context, target, input);
    }

    @Override
    public ChannelRefundNotificationHint identifyRefund(
            ChannelExecutionContext context, ChannelNotificationInput input) {
        if (context == null || context.binding().channel() != channel()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return codec.identifyRefund(context, input);
    }

    @Override
    public VerifiedChannelRefundNotification verifyRefund(
            ChannelExecutionContext context, PreparedChannelRefund target, ChannelNotificationInput input) {
        return codec.verifyRefund(context, target, input);
    }

    @Override
    public ChannelNotificationAcknowledgement acknowledgement(PaymentBrand channel, boolean accepted) {
        if (channel != channel()) {
            throw new CommonException(INVALID_ARGUMENT);
        }
        return new ChannelNotificationAcknowledgement(
                accepted ? 200 : 500,
                "application/json;charset=UTF-8",
                accepted
                        ? "{\"code\":\"SUCCESS\",\"message\":\"Success\"}"
                        : "{\"code\":\"FAIL\",\"message\":\"Processing failed\"}");
    }
}
