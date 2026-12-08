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
package io.github.loadup.payment.adapter.web;

import io.github.loadup.components.webmvc.ProtocolResponse;
import io.github.loadup.payment.app.port.PaymentChannelCallbackFacade;
import io.github.loadup.payment.app.port.RefundChannelCallbackFacade;
import io.github.loadup.payment.execution.model.ChannelNotificationAcknowledgement;
import io.github.loadup.payment.execution.model.ChannelNotificationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Receives and acknowledges channel payment callbacks. */
@RestController
@ProtocolResponse
@RequestMapping("/api/internal/v1/payment/channel-callbacks")
@Tag(name = "Payment channel callbacks")
public class PaymentChannelCallbackController {
    private static final String CALLBACK_METADATA_HEADER = "X-LoadUp-Callback-Metadata";
    private static final int MAX_CALLBACK_METADATA_BYTES = 4_096;
    private final PaymentChannelCallbackFacade callbacks;
    private final RefundChannelCallbackFacade refundCallbacks;

    public PaymentChannelCallbackController(
            PaymentChannelCallbackFacade callbacks, RefundChannelCallbackFacade refundCallbacks) {
        this.callbacks = callbacks;
        this.refundCallbacks = refundCallbacks;
    }

    @PostMapping("/{endpointRef}")
    @Operation(
            summary = "Receive a relayed signed channel notification",
            description = "Requires the Acquire service identity and callback scope.")
    @PreAuthorize("hasAuthority('pay:payment:callback:receive')")
    public ResponseEntity<String> receive(
            @PathVariable String endpointRef, HttpServletRequest request, Authentication authentication)
            throws IOException {
        requireAcquireService(authentication);
        return receive(endpointRef, request, callbacks::receive);
    }

    @PostMapping(value = "/{endpointRef}/refund")
    @Operation(
            summary = "Receive a relayed signed refund notification",
            description = "Requires the Acquire service identity and callback scope.")
    @PreAuthorize("hasAuthority('pay:payment:callback:receive')")
    public ResponseEntity<String> receiveRefund(
            @PathVariable String endpointRef, HttpServletRequest request, Authentication authentication)
            throws IOException {
        requireAcquireService(authentication);
        return receive(endpointRef, request, refundCallbacks::receive);
    }

    private void requireAcquireService(Authentication authentication) {
        if (authentication != null
                && authentication.isAuthenticated()
                && authentication.getCredentials() instanceof Jwt jwt
                && "SERVICE".equals(jwt.getClaimAsString("principal_type"))
                && "acquire".equals(jwt.getClaimAsString("service_id"))
                && "acquire".equals(jwt.getSubject())) {
            return;
        }
        throw new AccessDeniedException("Acquire service identity is required");
    }

    private ResponseEntity<String> receive(
            String endpointRef,
            HttpServletRequest request,
            BiFunction<String, ChannelNotificationInput, ChannelNotificationAcknowledgement> receiver)
            throws IOException {
        byte[] body = request.getInputStream().readNBytes(ChannelNotificationInput.MAX_BODY_BYTES + 1);
        if (body.length > ChannelNotificationInput.MAX_BODY_BYTES) {
            return ResponseEntity.status(413).build();
        }
        if (body.length == 0 || request.getQueryString() != null) {
            return ResponseEntity.badRequest().build();
        }
        try {
            var input = callbackInput(request, body);
            if (input == null) {
                return ResponseEntity.badRequest().build();
            }
            var acknowledgement = receiver.apply(endpointRef, input);
            return ResponseEntity.status(acknowledgement.httpStatus())
                    .cacheControl(CacheControl.noStore())
                    .contentType(MediaType.parseMediaType(acknowledgement.contentType()))
                    .body(acknowledgement.body());
        } catch (RuntimeException rejected) {
            // Unknown endpoints and unavailable protocol strategies cannot produce a successful
            // acknowledgement.
            return ResponseEntity.badRequest().build();
        }
    }

    private ChannelNotificationInput callbackInput(HttpServletRequest request, byte[] body) throws IOException {
        String metadata = request.getHeader(CALLBACK_METADATA_HEADER);
        String contentType;
        Map<String, List<String>> headers;
        if (metadata != null) {
            if (hasMultiple(request, CALLBACK_METADATA_HEADER) || metadata.length() > MAX_CALLBACK_METADATA_BYTES * 2) {
                return null;
            }
            var decoded = decodeMetadata(metadata);
            if (decoded == null) {
                return null;
            }
            contentType = decoded.contentType();
            headers = decoded.headers();
        } else {
            contentType = request.getContentType();
            headers = captureProviderHeaders(request);
        }
        if (contentType == null || contentType.isBlank() || contentType.length() > 256 || headers == null) {
            return null;
        }
        try {
            return new ChannelNotificationInput(contentType, headers, body);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private boolean hasMultiple(HttpServletRequest request, String name) {
        var values = request.getHeaders(name);
        return values != null && values.hasMoreElements() && hasNext(values);
    }

    private boolean hasNext(Enumeration<String> values) {
        values.nextElement();
        return values.hasMoreElements();
    }

    private Map<String, List<String>> captureProviderHeaders(HttpServletRequest request) {
        var headers = new HashMap<String, List<String>>();
        var names = request.getHeaderNames();
        while (names != null && names.hasMoreElements()) {
            if (headers.size() >= ChannelNotificationInput.MAX_HEADER_NAMES) {
                return null;
            }
            String name = names.nextElement();
            if (transportHeader(name)) {
                continue;
            }
            var values = request.getHeaders(name);
            if (values == null || !values.hasMoreElements()) {
                return null;
            }
            var captured = new ArrayList<String>();
            while (values.hasMoreElements() && captured.size() <= ChannelNotificationInput.MAX_HEADER_VALUES) {
                captured.add(values.nextElement());
            }
            if (headers.putIfAbsent(name, captured) != null) {
                return null;
            }
        }
        return headers;
    }

    private CallbackMetadata decodeMetadata(String encoded) {
        try {
            if (!encoded.matches("[A-Za-z0-9_-]+")) {
                return null;
            }
            byte[] bytes = Base64.getUrlDecoder().decode(encoded);
            if (bytes.length > MAX_CALLBACK_METADATA_BYTES) {
                return null;
            }
            String[] fields = new String(bytes, StandardCharsets.UTF_8).split("\\.", -1);
            if (fields.length < 3 || !"v1".equals(fields[0])) {
                return null;
            }
            int index = 1;
            String contentType = decodeField(fields[index++]);
            int count = Integer.parseInt(fields[index++]);
            if (count < 0 || count > ChannelNotificationInput.MAX_HEADER_NAMES) {
                return null;
            }
            var headers = new HashMap<String, List<String>>();
            for (int header = 0; header < count; header++) {
                if (index + 1 >= fields.length) {
                    return null;
                }
                String name = decodeField(fields[index++]);
                int valueCount = Integer.parseInt(fields[index++]);
                if (valueCount < 1 || valueCount > ChannelNotificationInput.MAX_HEADER_VALUES) {
                    return null;
                }
                var values = new ArrayList<String>();
                for (int value = 0; value < valueCount; value++) {
                    if (index >= fields.length) {
                        return null;
                    }
                    values.add(decodeField(fields[index++]));
                }
                if (transportHeader(name) || headers.putIfAbsent(name, values) != null) {
                    return null;
                }
            }
            return index == fields.length ? new CallbackMetadata(contentType, headers) : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private String decodeField(String field) {
        return new String(Base64.getUrlDecoder().decode(field), StandardCharsets.UTF_8);
    }

    private boolean transportHeader(String name) {
        String normalized = name.toLowerCase(Locale.ROOT);
        return List.of(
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
                                CALLBACK_METADATA_HEADER.toLowerCase(Locale.ROOT),
                                "x-tenant",
                                "x-tenant-code",
                                "x-deployment-code")
                        .contains(normalized)
                || normalized.startsWith("x-forwarded-")
                || normalized.startsWith("x-envoy-")
                || normalized.startsWith("x-tenant-")
                || normalized.startsWith("x-deployment-")
                || normalized.startsWith("x-loadup-");
    }

    private record CallbackMetadata(String contentType, Map<String, List<String>> headers) {}
}
