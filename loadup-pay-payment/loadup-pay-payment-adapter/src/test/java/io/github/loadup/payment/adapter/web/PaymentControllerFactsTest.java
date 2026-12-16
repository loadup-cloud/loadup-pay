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
package io.github.loadup.payment.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.contracts.payment.PaymentExecutionDTO;
import io.github.loadup.contracts.payment.PaymentSettlementFactsDTO;
import io.github.loadup.contracts.payment.PaymentState;
import io.github.loadup.payment.client.facade.PaymentAcceptanceFacade;
import io.github.loadup.payment.client.facade.PaymentAttemptFacade;
import io.github.loadup.payment.client.facade.PaymentControlFacade;
import io.github.loadup.payment.client.facade.PaymentInputFacade;
import io.github.loadup.payment.client.facade.PaymentOutcomeFacade;
import io.github.loadup.payment.client.facade.PaymentSettlementFactsFacade;
import io.github.loadup.payment.client.http.PaymentHttpService;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PaymentControllerFactsTest {
    private final PaymentInputFacade paymentInput = mock(PaymentInputFacade.class);
    private final PaymentControlFacade paymentControl = mock(PaymentControlFacade.class);
    private final PaymentAcceptanceFacade paymentAcceptance = mock(PaymentAcceptanceFacade.class);
    private final PaymentOutcomeFacade paymentOutcome = mock(PaymentOutcomeFacade.class);
    private final PaymentSettlementFactsFacade paymentSettlementFacts = mock(PaymentSettlementFactsFacade.class);
    private final PaymentAttemptFacade paymentAttempt = mock(PaymentAttemptFacade.class);
    private final PaymentController controller = new PaymentController(
            paymentInput, paymentControl, paymentAcceptance, paymentOutcome, paymentSettlementFacts, paymentAttempt);
    private final JsonMapper json = JsonUtil.customize(JsonMapper.builder()).build();

    @Test
    void servesAuthoritativeFactsEnvelopeAtContractPath() throws Exception {
        var expected = new PaymentSettlementFactsDTO(
                new PaymentExecutionDTO(
                        "payment-1",
                        "order-1",
                        "allocation-1",
                        100,
                        "CNY",
                        PaymentState.SUCCEEDED,
                        "attempt-1",
                        null,
                        "evidence-1",
                        2,
                        OffsetDateTime.parse("2026-12-16T10:00:00+08:00")),
                "operation-1",
                "merchant-1",
                false);
        when(paymentSettlementFacts.paymentFacts(any())).thenReturn(expected);
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(new JacksonJsonHttpMessageConverter(json))
                .build();

        var response = mvc.perform(MockMvcRequestBuilders.post(PaymentHttpService.FACTS_PATH)
                        .contentType("application/json")
                        .content("{\"id\":\"payment-1\"}"))
                .andReturn()
                .getResponse();

        assertEquals(200, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/json"));
        var captured = ArgumentCaptor.forClass(IdQuery.class);
        verify(paymentSettlementFacts).paymentFacts(captured.capture());
        assertEquals("payment-1", captured.getValue().id());
        var decoded = json.readValue(response.getContentAsString(StandardCharsets.UTF_8), SuccessResponse.class);
        assertEquals("SUCCESS", decoded.getResult().getCode());
        JsonNode body = json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
        assertEquals(
                "payment-1", body.path("data").path("payment").path("paymentId").asString());
        assertEquals("operation-1", body.path("data").path("limitOperationId").asString());
        assertEquals("merchant-1", body.path("data").path("payeeMerchantId").asString());
        assertFalse(body.path("data").path("executionFenced").asBoolean());
        verifyNoInteractions(paymentInput, paymentControl, paymentAcceptance, paymentOutcome, paymentAttempt);
    }
}
