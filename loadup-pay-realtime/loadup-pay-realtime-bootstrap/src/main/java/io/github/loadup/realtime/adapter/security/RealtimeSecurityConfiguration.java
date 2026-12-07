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
package io.github.loadup.realtime.adapter.security;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Verifies that realtime business runs behind the JWT resource server and a dedicated schema. */
@Component
public class RealtimeSecurityConfiguration implements InitializingBean {
    private final Environment environment;

    public RealtimeSecurityConfiguration(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        if (!environment.getProperty("loadup.security.resource-server.enabled", Boolean.class, false)) {
            throw new IllegalStateException("Realtime business requires the verified JWT resource server");
        }
        String schema = environment.getProperty("loadup.database.schema", "");
        if (schema.isBlank()) {
            throw new IllegalStateException("Realtime business requires a fixed database schema");
        }
    }
}
