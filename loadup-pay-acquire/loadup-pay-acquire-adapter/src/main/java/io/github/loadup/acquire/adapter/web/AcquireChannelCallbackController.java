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
package io.github.loadup.acquire.adapter.web;

import io.github.loadup.acquire.app.port.ChannelCallbackRelay;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public callback ingress; channel protocol handling remains inside Payment. */
@RestController
@RequestMapping("/api/acquire/channel-callbacks")
@Tag(name = "Acquire channel callbacks")
public class AcquireChannelCallbackController {
    static final int MAX_BODY_BYTES = 65_536;
    static final int MAX_HEADER_NAMES = 64;
    static final int MAX_HEADER_VALUES = 8;

    private final ChannelCallbackRelay callbacks;

    public AcquireChannelCallbackController(ChannelCallbackRelay callbacks) {
        this.callbacks = callbacks;
    }

    @PostMapping("/{endpointRef}")
    @Operation(summary = "Relay a native payment channel callback to Payment")
    public ResponseEntity<byte[]> receive(@PathVariable String endpointRef, HttpServletRequest request)
            throws IOException {
        return relay(endpointRef, false, request);
    }

    @PostMapping("/{endpointRef}/refund")
    @Operation(summary = "Relay a native refund channel callback to Payment")
    public ResponseEntity<byte[]> receiveRefund(@PathVariable String endpointRef, HttpServletRequest request)
            throws IOException {
        return relay(endpointRef, true, request);
    }

    private ResponseEntity<byte[]> relay(String endpointRef, boolean refund, HttpServletRequest request)
            throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            return ResponseEntity.status(413).build();
        }
        if (body.length == 0 || request.getQueryString() != null || request.getContentType() == null) {
            return ResponseEntity.badRequest().build();
        }
        try {
            var headers = new HashMap<String, List<String>>();
            var names = request.getHeaderNames();
            while (names != null && names.hasMoreElements()) {
                if (headers.size() >= MAX_HEADER_NAMES) {
                    return ResponseEntity.badRequest().build();
                }
                String name = names.nextElement();
                var values = request.getHeaders(name);
                if (values == null || !values.hasMoreElements()) {
                    return ResponseEntity.badRequest().build();
                }
                var captured = new ArrayList<String>();
                while (values.hasMoreElements() && captured.size() <= MAX_HEADER_VALUES) {
                    captured.add(values.nextElement());
                }
                if (headers.putIfAbsent(name, captured) != null) {
                    return ResponseEntity.badRequest().build();
                }
            }
            var acknowledgement = callbacks.relay(endpointRef, refund, request.getContentType(), headers, body);
            var response = ResponseEntity.status(acknowledgement.status()).cacheControl(CacheControl.noStore());
            if (acknowledgement.contentType() != null) {
                response.header(HttpHeaders.CONTENT_TYPE, acknowledgement.contentType());
            }
            return response.body(acknowledgement.body());
        } catch (IllegalArgumentException rejected) {
            return ResponseEntity.badRequest().build();
        }
    }
}
