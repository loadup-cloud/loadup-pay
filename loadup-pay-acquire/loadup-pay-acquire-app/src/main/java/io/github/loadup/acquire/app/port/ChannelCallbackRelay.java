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
package io.github.loadup.acquire.app.port;

import java.util.List;
import java.util.Map;

/** Relays a bounded native channel callback to Payment and returns its native acknowledgement. */
public interface ChannelCallbackRelay {
    Acknowledgement relay(
            String endpointRef, boolean refund, String contentType, Map<String, List<String>> headers, byte[] body);

    record Acknowledgement(int status, String contentType, byte[] body) {
        public Acknowledgement {
            body = body == null ? new byte[0] : body.clone();
        }

        @Override
        public byte[] body() {
            return body.clone();
        }
    }
}
