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
package io.github.loadup.payment.infrastructure.codec;

import static io.github.loadup.payment.client.error.PaymentResultCodeEnum.SNAPSHOT_INVALID;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.payment.app.port.PaymentAcceptanceCodec;
import io.github.loadup.payment.client.command.PaymentExecuteCommand;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.infrastructure.converter.PaymentIntentSnapshotConverter;
import io.github.loadup.payment.infrastructure.model.PaymentIntentSnapshot;
import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** JSON codec for stored payment acceptance snapshots. */
@Component
public class PaymentAcceptanceCodecImpl implements PaymentAcceptanceCodec {
    private final JsonMapper mapper;
    private final Validator validator;
    private final PaymentIntentSnapshotConverter snapshots;

    public PaymentAcceptanceCodecImpl(Validator validator, PaymentIntentSnapshotConverter snapshots) {
        this.mapper = JsonUtil.strictProtocol(JsonMapper.builder())
                .enable(
                        DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS,
                        DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
                // Only optional store and merchant location fields may be absent directly on v2 Terms.
                .withConfigOverride(
                        PaymentIntentSnapshot.Terms.class,
                        override -> override.setInclude(
                                JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.ALWAYS)))
                .build();
        this.validator = validator;
        this.snapshots = snapshots;
    }

    @Override
    public String encode(PaymentExecuteCommand command) {
        try {
            if (command == null || !validator.validate(command).isEmpty()) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            String payload = mapper.writeValueAsString(snapshots.toSnapshot(command));
            if (payload.getBytes(StandardCharsets.UTF_8).length > 262144) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return payload;
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public String checksum(String payload) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new ExceptionInInitializerError(impossible);
        }
    }

    @Override
    public PaymentExecuteCommand decode(StoredPaymentAcceptance stored) {
        try {
            if (stored.intentPayload().getBytes(StandardCharsets.UTF_8).length > 262144
                    || !checksum(stored.intentPayload()).equals(stored.payloadHash())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var tree = mapper.readTree(stored.intentPayload());
            if (tree.path("admittedTerms").path("terms") instanceof ObjectNode terms) {
                // The original v2 snapshot predates locations. Populate only optional creator parameters;
                // strict validation still requires every other field and the original canonical bytes.
                for (var field : List.of("storeId", "storeCode", "storeName", "merchantCode", "merchantName")) {
                    if (!terms.has(field)) {
                        terms.putNull(field);
                    }
                }
            }
            var value = mapper.treeToValue(tree, PaymentIntentSnapshot.class);
            if (!mapper.writeValueAsString(value).equals(stored.intentPayload())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            var payment = stored.payment();
            if (value == null
                    || !payment.id().equals(value.paymentId())
                    || !payment.orderId().equals(value.orderId())
                    || !payment.allocationId().equals(value.allocationId())
                    || !payment.payeeMerchantId().equals(value.payeeMerchantId())
                    || payment.amount().getCent() != value.amountMinor()
                    || !payment.amount().getCurrencyValue().equals(value.currency())
                    || !stored.admissionId().equals(value.admissionId())
                    || !stored.requestDigest().equals(value.requestDigest())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            // Storage constructors validate the frozen format. Current public Bean Validation is
            // ingress-only.
            return snapshots.toCommand(value);
        } catch (RuntimeException corrupt) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }
}
