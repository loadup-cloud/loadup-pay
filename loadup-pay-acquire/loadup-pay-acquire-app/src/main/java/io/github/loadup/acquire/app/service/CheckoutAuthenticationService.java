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
package io.github.loadup.acquire.app.service;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.SESSION_UNAUTHORIZED;

import io.github.loadup.acquire.app.port.CheckoutTokens;
import io.github.loadup.acquire.app.security.CashierActor;
import io.github.loadup.acquire.client.enums.CheckoutSessionState;
import io.github.loadup.acquire.domain.gateway.CheckoutSessionGateway;
import io.github.loadup.commons.error.CommonException;
import java.time.Clock;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;

/** Authenticates checkout requests against stored checkout sessions. */
@Service
public class CheckoutAuthenticationService {
    private final CheckoutSessionGateway sessions;
    private final CheckoutTokens tokens;
    private final OrderCreationTransactions transactions;
    private final Clock clock;

    public CheckoutAuthenticationService(
            CheckoutSessionGateway sessions,
            CheckoutTokens tokens,
            OrderCreationTransactions transactions,
            Clock clock) {
        this.sessions = sessions;
        this.tokens = tokens;
        this.transactions = transactions;
        this.clock = clock;
    }

    public CashierActor authenticate(String token, String origin) {
        // The deployment code header is validated at the entry point; this capability check grants the
        // session.
        if (token == null || token.length() > 108 || !token.matches("[A-Za-z0-9_-]{1,64}\\.[A-Za-z0-9_-]{43}")) {
            throw new CommonException(SESSION_UNAUTHORIZED);
        }
        String sessionId = token.substring(0, token.indexOf('.'));
        return transactions.guarded(() -> {
            var stored = sessions.find(sessionId).orElseThrow(() -> new CommonException(SESSION_UNAUTHORIZED));
            LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), clock.getZone());
            var state = stored.session().state();
            if (!tokens.matches(token, stored)
                    || stored.revokedAt() != null
                    || (state != CheckoutSessionState.ACTIVE && state != CheckoutSessionState.COMPLETED)
                    || !now.isBefore(stored.session().expiresAt())
                    || !stored.scope().permissions().contains("ORDER_SUMMARY")
                    || (origin != null && !origin.equals(stored.allowedOrigin()))) {
                throw new CommonException(SESSION_UNAUTHORIZED);
            }
            return new CashierActor(
                    sessionId, stored.session().orderId(), stored.session().expiresAt());
        });
    }
}
