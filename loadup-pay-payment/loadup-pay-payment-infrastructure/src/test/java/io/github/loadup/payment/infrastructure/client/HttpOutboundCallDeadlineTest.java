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
package io.github.loadup.payment.infrastructure.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.github.loadup.components.http.HttpTemplate;
import java.time.Duration;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HttpOutboundCallDeadlineTest {
    final HttpTemplate http = mock(HttpTemplate.class);
    final HttpOutboundCallDeadline deadline = new HttpOutboundCallDeadline(http);

    @BeforeEach
    void setup() {
        doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get())
                .when(http)
                .withDeadline(any(), any());
    }

    @Test
    void forwardsTheTotalBudgetAndCallToHttpTemplate() {
        assertEquals("result", deadline.within(Duration.ofMillis(750), () -> "result"));
        verify(http).withDeadline(eq(Duration.ofMillis(750)), any());
    }

    @Test
    void preservesHttpTemplateBudgetValidation() {
        doThrow(new IllegalArgumentException("invalid budget")).when(http).withDeadline(any(), any());
        assertThrows(IllegalArgumentException.class, () -> deadline.within(Duration.ZERO, () -> "never"));
        verify(http).withDeadline(eq(Duration.ZERO), any());
    }
}
