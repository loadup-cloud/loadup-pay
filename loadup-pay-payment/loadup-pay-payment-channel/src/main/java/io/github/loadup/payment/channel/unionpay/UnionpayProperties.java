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

import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("loadup.payment.channel.unionpay")
public record UnionpayProperties(String baseUrl, Map<String, Account> accounts) {
    public UnionpayProperties {
        if (!Set.of("https://gateway.95516.com", "https://gateway.test.95516.com")
                .contains(baseUrl)) {
            throw new IllegalArgumentException("Invalid ACP gateway");
        }
        accounts = accounts == null ? Map.of() : Map.copyOf(accounts);
    }

    /** Each binding revision pins both the signer and the trusted ACP verification certificate. */
    public record Account(
            String merId,
            String reference,
            String version,
            String signingKeyName,
            int signingKeyVersion,
            String certId,
            Path verificationCertificate,
            URI backUrl,
            URI frontUrl) {
        public Account {
            if (!merId.matches("[0-9]{15}")
                    || !certId.matches("[0-9]{1,64}")
                    || signingKeyVersion < 1
                    || signingKeyName.isBlank()
                    || reference.isBlank()
                    || version.isBlank()
                    || !verificationCertificate.isAbsolute()
                    || !valid(backUrl)
                    || backUrl.getQuery() != null
                    || !backUrl.getPath().matches("/api/acquire/channel-callbacks/[a-zA-Z0-9_-]{1,64}")
                    || frontUrl != null && !valid(frontUrl)) {
                throw new IllegalArgumentException("Invalid ACP account");
            }
        }

        private static boolean valid(URI url) {
            return url != null
                    && "https".equals(url.getScheme())
                    && url.getHost() != null
                    && url.getUserInfo() == null
                    && url.getFragment() == null
                    && url.toASCIIString().length() <= 248
                    && !url.toASCIIString().contains("&");
        }

        @Override
        public String toString() {
            return "Account[redacted]";
        }
    }
}
