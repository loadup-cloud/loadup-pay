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
package io.github.loadup.payment.channel.unionpay;

import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.kms.KmsTemplate;
import java.time.Clock;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

@AutoConfiguration
@ConditionalOnProperty(prefix = "loadup.payment.channel.unionpay", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(UnionpayProperties.class)
public class UnionpayAutoConfiguration {
    @Bean
    UnionpayProvider unionpayProvider(UnionpayProperties properties, KmsTemplate kms, HttpTemplate http, Clock clock) {
        return new UnionpayProvider(new AcpClient(properties, kms, http, clock), clock);
    }

    @Bean
    UnionpayQrActionCodec unionpayQrActionCodec(JsonMapper mapper) {
        return new UnionpayQrActionCodec(mapper);
    }

    @Bean
    UnionpayH5ActionCodec unionpayH5ActionCodec(JsonMapper mapper) {
        return new UnionpayH5ActionCodec(mapper);
    }
}
