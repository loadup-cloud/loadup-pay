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
package io.github.loadup.acquire.infrastructure.client;

import io.github.loadup.acquire.app.port.ChannelCallbackRelay;
import io.github.loadup.components.http.HttpCall;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.serviceauth.ServiceAccessTokens;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

/** Forwards callback bytes through the bounded, service-authenticated Payment HTTP client. */
@Component
public class PaymentChannelCallbackHttpClient implements ChannelCallbackRelay {
    static final String CALLBACK_METADATA_HEADER = "X-LoadUp-Callback-Metadata";
    static final int MAX_CALLBACK_BODY_BYTES = 65_536;
    static final int MAX_CALLBACK_HEADER_BYTES = 16_384;
    static final int MAX_CALLBACK_METADATA_BYTES = 4_096;
    private static final String PAYMENT_CALLBACK_CLIENT = "payment-callback";
    private static final String PAYMENT_CALLBACK_OPERATION = "callback";
    private static final String PAYMENT_REFUND_CALLBACK_OPERATION = "refund-callback";
    private static final String SERVICE_NAME = "acquire";
    private static final String PAYMENT_AUDIENCE = "payment";
    private static final List<String> TRANSPORT_HEADERS = List.of(
            "host",
            "accept",
            "accept-encoding",
            "accept-language",
            "content-type",
            "content-length",
            "transfer-encoding",
            "connection",
            "upgrade",
            "te",
            "trailer",
            "keep-alive",
            "authorization",
            "proxy-authorization",
            "cache-control",
            "pragma",
            "user-agent",
            "cookie",
            "origin",
            "referer",
            "forwarded",
            "via",
            "x-real-ip",
            "x-request-id",
            "traceparent",
            "tracestate",
            "baggage",
            "x-tenant",
            "x-tenant-code",
            "x-deployment-code",
            CALLBACK_METADATA_HEADER.toLowerCase(Locale.ROOT));

    private final HttpTemplate http;
    private final ServiceAccessTokens tokens;

    public PaymentChannelCallbackHttpClient(HttpTemplate http, ServiceAccessTokens tokens) {
        this.http = http;
        this.tokens = tokens;
    }

    @Override
    public Acknowledgement relay(
            String endpointRef, boolean refund, String contentType, Map<String, List<String>> headers, byte[] body) {
        if (endpointRef == null
                || !endpointRef.matches("[A-Za-z0-9_-]{1,64}")
                || contentType == null
                || contentType.isBlank()
                || contentType.length() > 256
                || body == null
                || body.length == 0
                || body.length > MAX_CALLBACK_BODY_BYTES) {
            throw new IllegalArgumentException("Invalid channel callback");
        }
        var providerHeaders = providerHeaders(headers);
        byte[] metadata = encodeMetadata(contentType, providerHeaders);
        if (metadata.length > MAX_CALLBACK_METADATA_BYTES) {
            throw new IllegalArgumentException("Channel callback headers exceed the relay limit");
        }
        String operation = refund ? PAYMENT_REFUND_CALLBACK_OPERATION : PAYMENT_CALLBACK_OPERATION;
        Map<String, String> transportHeaders = Map.of(
                HttpHeaders.AUTHORIZATION,
                "Bearer " + tokens.token(SERVICE_NAME, PAYMENT_AUDIENCE),
                HttpHeaders.CONTENT_TYPE,
                MediaType.APPLICATION_OCTET_STREAM_VALUE,
                HttpHeaders.ACCEPT,
                MediaType.ALL_VALUE,
                CALLBACK_METADATA_HEADER,
                Base64.getUrlEncoder().withoutPadding().encodeToString(metadata));
        try {
            ResponseEntity<byte[]> response = http.exchange(
                    PAYMENT_CALLBACK_CLIENT,
                    operation,
                    new HttpCall(Map.of("endpointRef", endpointRef), Map.of(), transportHeaders, body));
            return new Acknowledgement(
                    response.getStatusCode().value(),
                    response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE),
                    response.getBody());
        } catch (HttpCallException unavailable) {
            // Do not manufacture a successful provider acknowledgement when Payment did not answer.
            return new Acknowledgement(
                    502, MediaType.TEXT_PLAIN_VALUE, "callback relay unavailable".getBytes(StandardCharsets.UTF_8));
        }
    }

    private Map<String, List<String>> providerHeaders(Map<String, List<String>> headers) {
        if (headers == null || headers.size() > 64) {
            throw new IllegalArgumentException("Invalid channel callback headers");
        }
        var filtered = new HashMap<String, List<String>>();
        int length = 0;
        for (var entry : headers.entrySet()) {
            String name = entry.getKey();
            List<String> values = entry.getValue();
            if (name == null
                    || !name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,64}")
                    || values == null
                    || values.isEmpty()
                    || values.size() > 8) {
                throw new IllegalArgumentException("Invalid channel callback header");
            }
            String normalized = name.toLowerCase(Locale.ROOT);
            if (TRANSPORT_HEADERS.contains(normalized)
                    || normalized.startsWith("x-forwarded-")
                    || normalized.startsWith("x-envoy-")
                    || normalized.startsWith("x-tenant-")
                    || normalized.startsWith("x-deployment-")
                    || normalized.startsWith("x-loadup-")) {
                continue;
            }
            var copy = List.copyOf(values);
            for (String value : copy) {
                if (value == null || value.length() > 2048 || value.chars().anyMatch(Character::isISOControl)) {
                    throw new IllegalArgumentException("Invalid channel callback header value");
                }
                length += value.length();
            }
            if (length > MAX_CALLBACK_HEADER_BYTES || filtered.putIfAbsent(name, copy) != null) {
                throw new IllegalArgumentException("Invalid channel callback headers");
            }
        }
        return Map.copyOf(filtered);
    }

    private byte[] encodeMetadata(String contentType, Map<String, List<String>> headers) {
        var fields = new java.util.ArrayList<String>();
        fields.add("v1");
        fields.add(encodeField(contentType));
        fields.add(Integer.toString(headers.size()));
        headers.forEach((name, values) -> {
            fields.add(encodeField(name));
            fields.add(Integer.toString(values.size()));
            values.forEach(value -> fields.add(encodeField(value)));
        });
        return String.join(".", fields).getBytes(StandardCharsets.US_ASCII);
    }

    private String encodeField(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
