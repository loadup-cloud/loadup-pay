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
package io.github.loadup.acquire.app.security;

import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.ACTION_FORBIDDEN;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.validation.DomainChecks;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Resolves the actor and permission checks for reading or operating merchant notifications. */
@Component
public class MerchantNotificationAccess {
    private final MerchantNotificationActorProvider actors;
    private final String operationsService;

    public MerchantNotificationAccess(
            MerchantNotificationActorProvider actors,
            @Value("${loadup.modules.acquire.notification-operations-service-id:pay-ops}") String operationsService) {
        this.actors = actors;
        this.operationsService = DomainChecks.id(operationsService);
    }

    public MerchantNotificationActor reader() {
        var actor = actors.current();
        if (actor.merchant()) {
            if (!actor.permissions().contains("pay:acquire:notification:read")) {
                throw new CommonException(ACTION_FORBIDDEN);
            }
            return actor;
        }
        return operations(actor);
    }

    public MerchantNotificationActor operations() {
        return operations(actors.current());
    }

    private MerchantNotificationActor operations(MerchantNotificationActor actor) {
        if (!"SERVICE".equals(actor.principalType())
                || !operationsService.equals(actor.principalId())
                || !actor.permissions().contains("pay:acquire:notification:manage")) {
            throw new CommonException(ACTION_FORBIDDEN);
        }
        return actor;
    }
}
