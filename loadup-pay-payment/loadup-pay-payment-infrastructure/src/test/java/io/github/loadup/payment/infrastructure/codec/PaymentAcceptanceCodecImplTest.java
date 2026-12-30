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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.contracts.commercial.terms.AcquiringTermsDTO;
import io.github.loadup.contracts.commercial.terms.AdmittedOrderTermsDTO;
import io.github.loadup.contracts.commercial.terms.ChannelCapabilityDTO;
import io.github.loadup.contracts.commercial.terms.CheckoutTermsDTO;
import io.github.loadup.contracts.commercial.terms.FeeRefundPolicy;
import io.github.loadup.contracts.commercial.terms.FeeTermsDTO;
import io.github.loadup.contracts.commercial.terms.LimitPolicyRefDTO;
import io.github.loadup.contracts.commercial.terms.NotificationTermsDTO;
import io.github.loadup.contracts.commercial.terms.OrderTermsDTO;
import io.github.loadup.contracts.commercial.terms.PaymentTermsDTO;
import io.github.loadup.contracts.commercial.terms.RefundAllocationPolicy;
import io.github.loadup.contracts.commercial.terms.RefundAmountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundCountRestorePolicy;
import io.github.loadup.contracts.commercial.terms.RefundTermsDTO;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import io.github.loadup.payment.client.command.PaymentExecuteCommand;
import io.github.loadup.payment.domain.model.PaymentOrder;
import io.github.loadup.payment.domain.model.StoredPaymentAcceptance;
import io.github.loadup.payment.infrastructure.converter.PaymentIntentSnapshotConverter;
import io.github.loadup.payment.infrastructure.model.PaymentIntentSnapshot;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

class PaymentAcceptanceCodecImplTest {
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final JsonMapper mapper = JsonUtil.customize(JsonMapper.builder()).build();
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PaymentIntentSnapshotConverter.class.getPackageName());
    final PaymentIntentSnapshotConverter snapshots = context.getBean(PaymentIntentSnapshotConverter.class);
    final PaymentAcceptanceCodecImpl codec = new PaymentAcceptanceCodecImpl(validation.getValidator(), snapshots);

    static AcquiringTermsDTO terms(String storeId) {
        return new AcquiringTermsDTO(
                2,
                "scope",
                new CheckoutTermsDTO(false, false, "DEFAULT", List.of()),
                new OrderTermsDTO(600, 3600, UnpaidOrderAction.CLOSE, false, 0, 300),
                new PaymentTermsDTO(1, 100000, null, true),
                new FeeTermsDTO(new BigDecimal("0.003"), 0, RoundingMode.HALF_UP, 0, null, FeeRefundPolicy.NO_RETURN),
                new RefundTermsDTO(true, true, 86400, RefundAllocationPolicy.FIFO),
                new NotificationTermsDTO(false, null, null, 1000, 1, BigDecimal.valueOf(2), 60, 5, 3600),
                new LimitPolicyRefDTO(
                        "policy",
                        1,
                        "e".repeat(64),
                        false,
                        null,
                        RefundAmountRestorePolicy.NO_RESTORE,
                        RefundCountRestorePolicy.NO_RESTORE),
                List.of(new ChannelCapabilityDTO(PaymentBrand.WECHAT, AccessMode.DIRECT, Set.of(PaymentMethod.H5))),
                "routing-v1",
                "return-v1",
                storeId,
                storeId == null ? null : "STORE-01",
                storeId == null ? null : "Test Store",
                storeId == null ? null : "MERCHANT-01",
                storeId == null ? null : "Test Merchant");
    }

    @AfterEach
    void close() {
        validation.close();
        context.close();
    }

    PaymentExecuteCommand command() {
        return command(null);
    }

    PaymentExecuteCommand command(String storeId) {
        return new PaymentExecuteCommand(
                "payment",
                "order",
                "allocation",
                "admission",
                "merchant",
                9007199254740993L,
                "CNY",
                "a".repeat(64),
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
                "prepared-input",
                new AdmittedOrderTermsDTO(
                        "admission",
                        "order",
                        "merchant",
                        9007199254740993L,
                        "CNY",
                        "contract",
                        1,
                        1,
                        "snapshot",
                        "b".repeat(64),
                        terms(storeId)),
                "Payment acceptance test subject",
                OffsetDateTime.parse("2030-01-01T00:00:00+08:00"));
    }

    StoredPaymentAcceptance stored(PaymentExecuteCommand command, String payload, String hash) {
        return new StoredPaymentAcceptance(
                PaymentOrder.init(
                        command.paymentId(),
                        command.orderId(),
                        command.allocationId(),
                        command.payeeMerchantId(),
                        PaymentAmounts.cnyAmount(command.amountMinor(), command.currency()),
                        "operation",
                        LocalDateTime.of(2026, 10, 22, 12, 0)),
                "admission",
                "a".repeat(64),
                "acquire",
                payload,
                hash,
                null);
    }

    @Test
    void frozenCommandRoundTripsExactLongAmountsAndHidesPreparedInputInDiagnostics() {
        var value = command();
        String payload = codec.encode(value);
        var stored = stored(value, payload, codec.checksum(payload));
        assertEquals(value, codec.decode(stored));
        assertFalse(stored.toString().contains("prepared-input"));
        assertFalse(value.toString().contains("prepared-input"));
    }

    @Test
    void optionalStoreIdRetainsCanonicalV2AndBindsNewSnapshot() {
        var legacy = command();
        String withoutStore = codec.encode(legacy);
        for (var field : List.of("storeId", "storeCode", "storeName", "merchantCode", "merchantName")) {
            assertFalse(withoutStore.contains("\"" + field + "\""));
        }

        var scoped = command("store");
        String withStore = codec.encode(scoped);
        assertNotEquals(codec.checksum(withoutStore), codec.checksum(withStore));
        assertEquals(scoped, codec.decode(stored(scoped, withStore, codec.checksum(withStore))));

        String explicitNull = withStore.replace("\"storeId\":\"store\"", "\"storeId\":null");
        assertNotEquals(withStore, explicitNull);
        assertThrows(
                CommonException.class, () -> codec.decode(stored(legacy, explicitNull, codec.checksum(explicitNull))));

        var rate = new BigDecimal("0.003000000000000000000000000100");
        String precise = withoutStore.replace("\"rate\":0.003", "\"rate\":" + rate);
        assertNotEquals(withoutStore, precise);
        var restored = codec.decode(stored(legacy, precise, codec.checksum(precise)));
        assertEquals(rate, restored.admittedTerms().terms().fee().rate());
        assertEquals(precise, codec.encode(restored));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Asia/Shanghai", "UTC"})
    @ResourceLock(Resources.TIME_ZONE)
    void restoresCheckedInPaymentV2Snapshot(String zone) throws Exception {
        var previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(zone));
            verifyHistoricalSnapshot(zone);
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    private void verifyHistoricalSnapshot(String zone) throws Exception {
        // This payload follows Payment's v2 storage schema with frozen checkout options.
        String payload;
        try (var input = getClass().getResourceAsStream("/payment/payment-acceptance-v2.json")) {
            Assertions.assertNotNull(input);
            payload = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        String expectedChecksum = "8c716360369f87edd29cad804a020e17cd8c27f202681f60daaca95b30450fc2";
        assertEquals(expectedChecksum, codec.checksum(payload));

        var value = command();
        var restored = codec.decode(stored(value, payload, expectedChecksum));
        assertEquals(value, restored);
        assertEquals(9007199254740993L, restored.amountMinor());
        assertEquals("merchant", restored.payeeMerchantId());
        assertEquals("contract", restored.admittedTerms().contractId());
        assertEquals(
                new BigDecimal("0.003"), restored.admittedTerms().terms().fee().rate());
        assertEquals("policy", restored.admittedTerms().terms().limits().policyId());
        assertEquals("Payment acceptance test subject", restored.subject());
        assertEquals(
                Instant.parse("2029-12-31T16:00:00Z"), restored.payableUntil().toInstant());
        if ("Asia/Shanghai".equals(zone)) {
            Assertions.assertArrayEquals(
                    payload.getBytes(StandardCharsets.UTF_8),
                    codec.encode(restored).getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void changedPayloadCannotPassItsOriginalChecksum() {
        var value = command();
        String payload = codec.encode(value);
        assertThrows(
                CommonException.class,
                () -> codec.decode(
                        stored(value, payload.replace("merchant", "other-merchant"), codec.checksum(payload))));
    }

    @Test
    void aValidChecksumCannotRebindThePaymentToAnotherHeader() {
        var value = command();
        String payload =
                codec.encode(value).replace("\"allocationId\":\"allocation\"", "\"allocationId\":\"other-allocation\"");
        assertThrows(CommonException.class, () -> codec.decode(stored(value, payload, codec.checksum(payload))));
    }

    @Test
    void unknownFieldsAndMissingRequiredContractFactsCannotBeTrusted() {
        var value = command();
        String payload = codec.encode(value);
        String extra = "{\"unsupported\":true," + payload.substring(1);
        assertThrows(CommonException.class, () -> codec.decode(stored(value, extra, codec.checksum(extra))));
        String invalid = payload.replace("\"contractId\":\"contract\"", "\"contractId\":null");
        assertNotEquals(payload, invalid);
        assertThrows(CommonException.class, () -> codec.decode(stored(value, invalid, codec.checksum(invalid))));
    }

    @Test
    void storageFormatDoesNotFollowPublicDtoJsonNamesOrTheApiNamingStrategy() {
        var value = command();
        var apiMapper = mapper.rebuild()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .addMixIn(PaymentExecuteCommand.class, RenamedCommand.class)
                .addMixIn(AdmittedOrderTermsDTO.class, RenamedAdmission.class)
                .build();
        var apiPayload = apiMapper.writeValueAsString(value);
        Assertions.assertTrue(apiPayload.contains("apiPaymentId"));
        Assertions.assertTrue(apiPayload.contains("apiContractId"));
        var independent = new PaymentAcceptanceCodecImpl(validation.getValidator(), snapshots);
        var payload = independent.encode(value);
        Assertions.assertTrue(payload.contains("\"format\":\"" + PaymentIntentSnapshot.FORMAT + "\""));
        Assertions.assertTrue(payload.contains("\"paymentId\":\"payment\""));
        Assertions.assertTrue(payload.contains("\"contractId\":\"contract\""));
        assertFalse(payload.contains("apiPaymentId"));
        assertFalse(payload.contains("apiContractId"));
        assertFalse(payload.contains("payment_id"));
        assertFalse(payload.contains("\"choice\""));
        assertEquals(value, independent.decode(stored(value, payload, codec.checksum(payload))));
        assertFalse(snapshots.toSnapshot(value).toString().contains("prepared-input"));
    }

    @Test
    void restorationUsesFrozenStorageValidationInsteadOfCurrentPublicCommandBeanValidation() {
        var value = command();
        var payload = codec.encode(value);
        var currentPublicValidation = Mockito.mock(Validator.class);
        var reader = new PaymentAcceptanceCodecImpl(currentPublicValidation, snapshots);
        assertEquals(value, reader.decode(stored(value, payload, codec.checksum(payload))));
        Mockito.verifyNoInteractions(currentPublicValidation);
    }

    @Test
    void validChecksumsCannotMakeUnsupportedBareCrossOwnerOrLossySnapshotsReadable() {
        var value = command();
        var payload = codec.encode(value);
        var variants = List.of(
                mapper.writeValueAsString(value),
                payload.replace(PaymentIntentSnapshot.FORMAT, "unsupported.intent.v99"),
                payload.replace(PaymentIntentSnapshot.FORMAT, "pay.acquire.payment-intent.v2"),
                payload.replace(
                        "\"amountMinor\":" + value.amountMinor(), "\"amountMinor\":" + value.amountMinor() + ".5"),
                payload.replace(
                        "\"channel\":\"" + value.choice().channel().name() + "\"",
                        "\"channel\":" + value.choice().channel().ordinal()),
                payload.replace("\"allowExactRemainderBelowMin\":true", "\"allowExactRemainderBelowMin\":null"),
                payload.replace("\"maxSuccessfulPayments\":null,", ""),
                payload.replace(
                        "\"contractId\":\"contract\"", "\"contractId\":\"contract\",\"contractId\":\"contract\""),
                payload.replace("\"waitSeconds\":600", "\"waitSeconds\":600,\"futurePolicy\":true"),
                payload + " {}");
        for (var invalid : variants) {
            assertNotEquals(payload, invalid);
            assertThrows(CommonException.class, () -> codec.decode(stored(value, invalid, codec.checksum(invalid))));
        }
    }

    @Test
    void snapshotCopiesEveryFrozenRuleAndKeepsNestedCollectionsImmutable() {
        var original = command();
        var snapshot = snapshots.toSnapshot(original);
        assertEquals(original, snapshots.toCommand(snapshot));
        assertEquals(
                original.admittedTerms().terms().fee().rate(),
                snapshot.admittedTerms().terms().fee().rate());
        assertEquals(
                original.admittedTerms().terms().limits().policyHash(),
                snapshot.admittedTerms().terms().limits().policyHash());
        assertEquals(
                original.payableUntil().toInstant(),
                OffsetDateTime.parse(snapshot.payableUntil()).toInstant());
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.admittedTerms().terms().capabilities().clear());
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.admittedTerms()
                        .terms()
                        .capabilities()
                        .getFirst()
                        .methods()
                        .clear());
    }

    abstract static class RenamedCommand {
        @JsonProperty("apiPaymentId")
        public abstract String paymentId();
    }

    abstract static class RenamedAdmission {
        @JsonProperty("apiContractId")
        public abstract String contractId();
    }
}
