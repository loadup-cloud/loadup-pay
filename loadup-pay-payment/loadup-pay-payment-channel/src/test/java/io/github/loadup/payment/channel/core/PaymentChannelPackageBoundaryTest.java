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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Keeps the channel package dependencies directional within the shared JAR.
 */
class PaymentChannelPackageBoundaryTest {
    private static final String CHANNEL_IMPORT =
            "(?m)^import\\s+(?:static\\s+)?io\\.github\\.loadup\\.payment\\.channel\\.";
    private static final Pattern BUSINESS_REFERENCE =
            Pattern.compile("(?m)^import\\s+(?:static\\s+)?io\\.github\\.loadup\\."
                    + "(?:payment\\.(?!(?:channel|execution)\\.)"
                    + "|(?:pay|acquire|realtime|merchantcenter|productcenter|limitcenter)\\.)");
    private static final Pattern CORE_REFERENCE = Pattern.compile(CHANNEL_IMPORT + "core\\.");
    private static final Pattern API_REFERENCE = Pattern.compile(CHANNEL_IMPORT + "api\\.");
    private static final Pattern ALIPAY_REFERENCE = Pattern.compile(CHANNEL_IMPORT + "alipay\\.");
    private static final Pattern WECHAT_REFERENCE = Pattern.compile(CHANNEL_IMPORT + "wechat\\.");
    private static final Pattern SPRING_REFERENCE = Pattern.compile("\\borg\\.springframework\\.");
    private static final Pattern VENDOR_ACTION_REFERENCE = Pattern.compile(
            "(?m)^import\\s+io\\.github\\.loadup\\.payment\\.execution\\.model\\.(Alipay|Wechat)[A-Za-z]*;");
    private static final Pattern NAMED_AUTO_CONFIGURATION_ORDERING =
            Pattern.compile("\\bafterName\\s*=|\\bbeforeName\\s*=");

    @Test
    void apiHasNoSpringOrVendorImplementationDependency() throws IOException {
        var api = productionSources("api");
        assertFalse(api.isEmpty());
        for (var source : api) {
            var text = Files.readString(source);
            assertFalse(SPRING_REFERENCE.matcher(text).find(), source + " must stay free of Spring");
            assertFalse(CORE_REFERENCE.matcher(text).find(), source + " must not depend on channel-core");
            assertFalse(ALIPAY_REFERENCE.matcher(text).find(), source + " must not depend on the Alipay binder");
            assertFalse(WECHAT_REFERENCE.matcher(text).find(), source + " must not depend on the WeChat binder");
            assertFalse(BUSINESS_REFERENCE.matcher(text).find(), source + " must not depend on a Pay service");
        }
    }

    @Test
    void coreUsesTheApiWithoutDependingOnVendorImplementations() throws IOException {
        var core = productionSources("core");
        assertFalse(core.isEmpty());
        for (var source : core) {
            var text = Files.readString(source);
            assertFalse(ALIPAY_REFERENCE.matcher(text).find(), source + " must not depend on the Alipay binder");
            assertFalse(WECHAT_REFERENCE.matcher(text).find(), source + " must not depend on the WeChat binder");
            assertFalse(VENDOR_ACTION_REFERENCE.matcher(text).find(), source + " must not encode vendor action types");
            assertFalse(BUSINESS_REFERENCE.matcher(text).find(), source + " must not depend on a Pay service");
        }
        assertTrue(core.stream().anyMatch(source -> {
            try {
                return API_REFERENCE.matcher(Files.readString(source)).find();
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
        }));
    }

    @Test
    void vendorBindersDoNotDependOnCoreOrEachOther() throws IOException {
        var alipay = productionSources("alipay");
        var wechat = productionSources("wechat");
        assertFalse(alipay.isEmpty());
        assertFalse(wechat.isEmpty());
        for (var source : alipay) {
            var text = Files.readString(source);
            assertFalse(CORE_REFERENCE.matcher(text).find(), source + " must not depend on channel-core");
            assertFalse(WECHAT_REFERENCE.matcher(text).find(), source + " must not depend on the WeChat binder");
            assertFalse(
                    NAMED_AUTO_CONFIGURATION_ORDERING.matcher(text).find(),
                    source + " must rely on provider collection");
            assertFalse(BUSINESS_REFERENCE.matcher(text).find(), source + " must not depend on a Pay service");
        }
        for (var source : wechat) {
            var text = Files.readString(source);
            assertFalse(CORE_REFERENCE.matcher(text).find(), source + " must not depend on channel-core");
            assertFalse(ALIPAY_REFERENCE.matcher(text).find(), source + " must not depend on the Alipay binder");
            assertFalse(
                    NAMED_AUTO_CONFIGURATION_ORDERING.matcher(text).find(),
                    source + " must rely on provider collection");
            assertFalse(BUSINESS_REFERENCE.matcher(text).find(), source + " must not depend on a Pay service");
        }
    }

    private static List<Path> productionSources(String packageSegment) throws IOException {
        var sourceRoot =
                Path.of("src/main/java/io/github/loadup/payment/channel").resolve(packageSegment);
        try (var sources = Files.walk(sourceRoot)) {
            return sources.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .toList();
        }
    }
}
