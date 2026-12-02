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
package io.github.loadup.payment.channel.core;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.money.Money;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.channel.api.spi.ChannelNotificationProvider;
import io.github.loadup.payment.execution.model.AlipayAccountIdentity;
import io.github.loadup.payment.execution.model.ChannelAccountIdentity;
import io.github.loadup.payment.execution.model.ChannelBindingRevision;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.ChannelNotificationAcknowledgement;
import io.github.loadup.payment.execution.model.ChannelNotificationHint;
import io.github.loadup.payment.execution.model.ChannelNotificationInput;
import io.github.loadup.payment.execution.model.ChannelPaymentIdentity;
import io.github.loadup.payment.execution.model.ChannelPaymentTarget;
import io.github.loadup.payment.execution.model.VerifiedChannelNotification;
import io.github.loadup.payment.execution.model.WechatAccountIdentity;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DefaultChannelNotificationFacadeTest {
    private static final Money AMOUNT = Money.ofMinor(125_000, "CNY");
    private static final String HASH = "a".repeat(64);
    private static final String ORDER_NO = "order-request-18";

    private final ChannelNotificationProvider alipay = provider(PaymentBrand.ALIPAY);
    private final ChannelNotificationProvider wechat = provider(PaymentBrand.WECHAT);
    private final DefaultChannelNotificationFacade facade =
            new DefaultChannelNotificationFacade(List.of(alipay, wechat));
    private final ChannelNotificationInput input = new ChannelNotificationInput(
            "application/x-www-form-urlencoded", Map.of(), "notify=untrusted".getBytes(StandardCharsets.US_ASCII));

    private static ChannelNotificationProvider provider(PaymentBrand channel) {
        var provider = mock(ChannelNotificationProvider.class);
        when(provider.channel()).thenReturn(channel);
        return provider;
    }

    private static ChannelExecutionContext context(PaymentBrand channel, String revision, String hash) {
        ChannelAccountIdentity identity = channel == PaymentBrand.ALIPAY
                ? new AlipayAccountIdentity("app", "seller", null, null, null)
                : new WechatAccountIdentity("app", "merchant", null, null);
        var binding = new ChannelBindingRevision(
                revision,
                "merchant",
                channel,
                AccessMode.DIRECT,
                hash,
                "credential",
                "1",
                identity,
                Set.of(PaymentMethod.PAYMENT_CODE));
        return new ChannelExecutionContext(binding);
    }

    private static ChannelPaymentTarget target(
            PaymentBrand channel, String revision, String hash, String requestNo, Money amount) {
        return new ChannelPaymentTarget(
                new ChannelPaymentIdentity("payment-1", "attempt-1", channel, revision, hash, requestNo), amount);
    }

    private static VerifiedChannelNotification verified(ChannelPaymentIdentity identity, Money amount) {
        return new VerifiedChannelNotification(
                identity, amount, "notification-18", "trade-18", "TRADE_SUCCESS", "f".repeat(64));
    }

    @Test
    void routesIdentifyVerifyAndAcknowledgementToTheSelectedStrategy() {
        var context = context(PaymentBrand.ALIPAY, "revision-1", HASH);
        var target = target(PaymentBrand.ALIPAY, "revision-1", HASH, ORDER_NO, AMOUNT);
        var hint = new ChannelNotificationHint(ORDER_NO);
        var verified = verified(target.identity(), AMOUNT);
        var acknowledgement = new ChannelNotificationAcknowledgement(200, "text/plain; charset=utf-8", "success");
        var rejectedAcknowledgement =
                new ChannelNotificationAcknowledgement(500, "text/plain; charset=utf-8", "failure");
        when(alipay.identify(context, input)).thenReturn(hint);
        when(alipay.verify(context, target, input)).thenReturn(verified);
        when(alipay.acknowledgement(PaymentBrand.ALIPAY, true)).thenReturn(acknowledgement);
        when(alipay.acknowledgement(PaymentBrand.ALIPAY, false)).thenReturn(rejectedAcknowledgement);
        clearInvocations(alipay, wechat);

        assertSame(hint, facade.identify(context, input));
        assertSame(verified, facade.verify(context, target, input));
        assertSame(acknowledgement, facade.acknowledgement(PaymentBrand.ALIPAY, true));
        assertSame(rejectedAcknowledgement, facade.acknowledgement(PaymentBrand.ALIPAY, false));

        verify(alipay).identify(context, input);
        verify(alipay).verify(context, target, input);
        verify(alipay).acknowledgement(PaymentBrand.ALIPAY, true);
        verify(alipay).acknowledgement(PaymentBrand.ALIPAY, false);
        verifyNoInteractions(wechat);
    }

    @Test
    void duplicateAndMissingProvidersAreRejected() {
        assertThrows(
                CommonException.class,
                () -> new DefaultChannelNotificationFacade(List.of(alipay, provider(PaymentBrand.ALIPAY))));
        var withoutWechat = new DefaultChannelNotificationFacade(List.of(alipay));
        var context = context(PaymentBrand.WECHAT, "wx-revision", HASH);
        assertThrows(CommonException.class, () -> withoutWechat.identify(context, input));
        assertThrows(CommonException.class, () -> withoutWechat.acknowledgement(PaymentBrand.WECHAT, false));
        var target = target(PaymentBrand.WECHAT, "wx-revision", HASH, ORDER_NO, AMOUNT);
        assertThrows(CommonException.class, () -> withoutWechat.verify(context, target, input));
    }

    @Test
    void verifyRejectsFrozenBindingMismatchBeforeCallingProvider() {
        clearInvocations(alipay, wechat);
        var context = context(PaymentBrand.ALIPAY, "revision-1", HASH);
        var target = target(PaymentBrand.ALIPAY, "revision-1", HASH, ORDER_NO, AMOUNT);
        assertThrows(
                CommonException.class,
                () -> facade.verify(context(PaymentBrand.WECHAT, "wx-revision", HASH), target, input));
        assertThrows(
                CommonException.class,
                () -> facade.verify(context(PaymentBrand.ALIPAY, "wrong-revision", HASH), target, input));
        assertThrows(
                CommonException.class,
                () -> facade.verify(context(PaymentBrand.ALIPAY, "revision-1", "b".repeat(64)), target, input));
        verifyNoInteractions(alipay, wechat);
    }

    @Test
    void verifyRejectsProviderIdentityOrAmountMismatch() {
        var context = context(PaymentBrand.ALIPAY, "revision-1", HASH);
        var target = target(PaymentBrand.ALIPAY, "revision-1", HASH, ORDER_NO, AMOUNT);
        var wrongIdentity = new ChannelPaymentIdentity(
                "other-payment",
                target.identity().attemptId(),
                PaymentBrand.ALIPAY,
                target.identity().bindingRevisionId(),
                target.identity().accountScopeHash(),
                ORDER_NO);
        when(alipay.verify(context, target, input)).thenReturn(verified(wrongIdentity, AMOUNT));
        assertThrows(CommonException.class, () -> facade.verify(context, target, input));
        when(alipay.verify(context, target, input))
                .thenReturn(verified(target.identity(), Money.ofMinor(125_001, "CNY")));
        assertThrows(CommonException.class, () -> facade.verify(context, target, input));
    }
}
