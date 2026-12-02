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
package io.github.loadup.limitcenter.infrastructure.client;

import static io.github.loadup.limitcenter.client.error.LimitCenterResultCodeEnum.INVALID_STATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.contracts.event.payment.RefundOutcomeEventDTO;
import io.github.loadup.contracts.event.payment.RefundState;
import io.github.loadup.limitcenter.infrastructure.converter.RemoteContractConverter;
import io.github.loadup.payment.client.dto.RefundSettlementFactsDTO;
import io.github.loadup.payment.client.http.PaymentHttpService;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = RemoteContractMapperTestConfiguration.class)
class PaymentEvidenceHttpClientTest {
    final PaymentHttpService paymentHttp = mock(PaymentHttpService.class);
    final RefundSettlementFactsDTO remoteFacts = new RefundSettlementFactsDTO(
            new RefundOutcomeEventDTO(
                    "refund",
                    "request",
                    "payment",
                    "order",
                    "operation",
                    "merchant",
                    1000,
                    "CNY",
                    RefundState.SUCCEEDED,
                    3,
                    1000,
                    "refund-evidence",
                    null),
            2000,
            4,
            "payment-evidence",
            "attempt",
            OffsetDateTime.parse("2026-10-23T12:00:00+08:00"),
            5);

    PaymentEvidenceHttpClient client;

    @Autowired
    RemoteContractConverter contracts;

    @BeforeEach
    void setup() {
        client = new PaymentEvidenceHttpClient(paymentHttp, contracts);
        doAnswer(invocation -> {
                    return SuccessResponse.of(remoteFacts);
                })
                .when(paymentHttp)
                .refundFacts(any());
    }

    @Test
    void refundFactsUsesItsNamedOperationAndTypedQuery() {
        var expected = contracts.toLocal(remoteFacts);
        assertEquals(expected, client.refundFacts("refund"));
        verify(paymentHttp).refundFacts(eq(new IdQuery("refund")));
    }

    @Test
    void refundFactsCannotRemainInsideAnOuterTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertSame(
                    INVALID_STATE,
                    assertThrows(CommonException.class, () -> client.refundFacts("refund"))
                            .getResultCode());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(paymentHttp);
    }
}
