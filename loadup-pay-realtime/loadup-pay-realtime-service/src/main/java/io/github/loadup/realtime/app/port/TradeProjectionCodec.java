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
package io.github.loadup.realtime.app.port;

import io.github.loadup.commons.event.EventEnvelope;
import io.github.loadup.realtime.domain.model.TradeOrderProjection;
import io.github.loadup.realtime.domain.model.TradePaymentProjection;
import io.github.loadup.realtime.domain.model.TradeRefundProjection;
import io.github.loadup.realtime.domain.model.TradeRefundRequestProjection;
import io.github.loadup.realtime.domain.model.TradeRefundSummary;
import java.time.LocalDateTime;

/** Encodes projections and decodes stored projection payloads. */
public interface TradeProjectionCodec {
    String encode(TradeOrderProjection value);

    String encode(TradePaymentProjection value);

    String encode(TradeRefundProjection value);

    String encode(TradeRefundSummary value);

    String encode(TradeRefundRequestProjection value);

    TradeOrderProjection order(String payload, String hash, LocalDateTime snapshotAt);

    TradePaymentProjection payment(String payload, String hash, LocalDateTime snapshotAt);

    TradeRefundProjection refund(String payload, String hash, LocalDateTime snapshotAt);

    TradeRefundSummary summary(String payload, String hash, LocalDateTime snapshotAt);

    TradeRefundRequestProjection refundRequest(String payload, String hash, LocalDateTime snapshotAt);

    String hash(String payload);

    String requestDigest(String service, EventEnvelope<?> event, String factsHash);
}
