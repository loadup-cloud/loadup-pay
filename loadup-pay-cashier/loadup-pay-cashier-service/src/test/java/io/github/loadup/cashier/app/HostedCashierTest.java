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
package io.github.loadup.cashier.app;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.cashier.client.command.CashierPaymentRecoverCommand;
import io.github.loadup.cashier.client.command.CashierPaymentStartCommand;
import io.github.loadup.cashier.domain.WalletEnvironment;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import java.util.HashMap;
import org.junit.jupiter.api.Test;

class HostedCashierTest {
    private final SessionGateway sessions = mock(SessionGateway.class);
    private final RequestContext context = mock(RequestContext.class);
    private final HostedCashier cashier = new HostedCashier(sessions, context);
    private final PaymentChoiceDTO alipay = new PaymentChoiceDTO(PaymentBrand.ALIPAY, PaymentMethod.H5);

    @Test
    void forgedAlipayChoiceInWechatIsRejectedBeforePayerResolution() {
        var headers = new HashMap<String, String>();
        when(context.headers()).thenReturn(headers);
        when(context.options()).thenReturn(WalletEnvironment.supported("MicroMessenger/8"));
        var command = new CashierPaymentStartCommand("order", "action", 100, alipay);
        assertThrows(CommonException.class, () -> cashier.startPayment(command));
        verify(context, never()).attachPayer(headers, alipay);
        verifyNoInteractions(sessions);
    }

    @Test
    void recoveryKeepsOriginalChoiceWithoutRequiringNewAuthorization() {
        var headers = new HashMap<String, String>();
        headers.put("X-Checkout-Options", "NONE");
        when(context.headers()).thenReturn(headers);
        var command = new CashierPaymentRecoverCommand("order", "action", 100, alipay);
        cashier.recoverPayment(command);
        verify(sessions).recover(headers, command);
        verify(context, never()).attachPayer(headers, alipay);
        verify(context, never()).options();
    }
}
