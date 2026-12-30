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
package io.github.loadup.acquire.infrastructure.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.loadup.acquire.app.port.PaymentAcceptanceRequest;
import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.acquire.domain.model.AllocationState;
import io.github.loadup.acquire.domain.model.OrderPaymentAllocation;
import io.github.loadup.acquire.domain.model.OrderPaymentPolicy;
import io.github.loadup.acquire.domain.model.StoredPaymentAllocation;
import io.github.loadup.acquire.infrastructure.converter.PaymentInitiationStorageConverter;
import io.github.loadup.acquire.infrastructure.converter.PaymentIntentSnapshotConverter;
import io.github.loadup.acquire.infrastructure.model.PaymentIntentSnapshot;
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
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import io.github.loadup.contracts.payment.AccessMode;
import io.github.loadup.contracts.payment.PaymentAmounts;
import io.github.loadup.contracts.payment.PaymentBrand;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import io.github.loadup.contracts.payment.PaymentMethod;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

class PaymentInitiationPersistenceTest {
    static final long AMOUNT = 9007199254740993L;
    final ValidatorFactory validation = Validation.buildDefaultValidatorFactory();
    final JsonMapper mapper = JsonUtil.customize(JsonMapper.builder()).build();
    final OrderCreationCodecImpl hashes = new OrderCreationCodecImpl(mapper, validation.getValidator());
    final AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(PaymentInitiationStorageConverter.class.getPackageName());
    final PaymentInitiationStorageConverter converter = context.getBean(PaymentInitiationStorageConverter.class);
    final PaymentIntentSnapshotConverter snapshots = context.getBean(PaymentIntentSnapshotConverter.class);
    final PaymentInitiationCodecImpl codec =
            new PaymentInitiationCodecImpl(validation.getValidator(), hashes, snapshots);

    static AcquiringTermsDTO terms(String storeId) {
        return new AcquiringTermsDTO(
                2,
                "scope",
                new CheckoutTermsDTO(false, false, "DEFAULT", List.of()),
                new OrderTermsDTO(600, 3600, UnpaidOrderAction.CLOSE, false, 0, 300),
                new PaymentTermsDTO(1, Long.MAX_VALUE, null, true),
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
        context.close();
        validation.close();
    }

    PaymentAcceptanceRequest command() {
        return command(null);
    }

    PaymentAcceptanceRequest command(String storeId) {
        return new PaymentAcceptanceRequest(
                "payment",
                "order",
                "allocation",
                "admission",
                "merchant",
                AMOUNT,
                "CNY",
                "a".repeat(64),
                new PaymentChoiceDTO(PaymentBrand.WECHAT, PaymentMethod.H5),
                null,
                new AdmittedOrderTermsDTO(
                        "admission",
                        "order",
                        "merchant",
                        AMOUNT,
                        "CNY",
                        "contract",
                        1,
                        1,
                        "snapshot",
                        "b".repeat(64),
                        terms(storeId)),
                "Payment initiation test subject",
                OffsetDateTime.parse("2030-01-01T00:00:00+08:00"));
    }

    StoredPaymentAllocation stored(String payload, String hash) {
        var allocation = new OrderPaymentAllocation(
                "allocation",
                "order",
                "payment",
                "merchant/" + "c".repeat(64),
                "action",
                "a".repeat(64),
                PaymentAmounts.cnyAmount(AMOUNT, "CNY"),
                AllocationState.HELD,
                0);
        return new StoredPaymentAllocation(allocation, "c".repeat(64), payload, hash, 0);
    }

    @Test
    void readsAndWritesTheFrozenV2Snapshot() throws IOException {
        String legacy;
        try (var stream = Objects.requireNonNull(getClass().getResourceAsStream("/acquire/payment-intent-v2.json"))) {
            legacy = new String(stream.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        var original = stored(legacy, hashes.checksum(legacy));
        var restored = codec.decode(original);
        assertEquals(command(), restored);
        // The original command normalized deadlines to the deployment zone before persisting them.
        var localSnapshot = legacy.replace(
                "\"payableUntil\":\"2029-12-31T16:00Z\"", "\"payableUntil\":\"" + restored.payableUntil() + "\"");
        assertEquals(localSnapshot, codec.encode(restored));
    }

    @Test
    void exactLongAmountsAndFrozenTermsRoundTripThroughJsonAndStorage() {
        String payload = codec.encode(command());
        var value = stored(payload, hashes.checksum(payload));
        assertEquals(command(), codec.decode(value));
        var row = converter.toAllocationDO(value);
        assertNull(row.getCreatedAt());
        var restored = converter.toStored(row, converter.toAllocation(row));
        assertEquals(value, restored);
        assertEquals(command(), codec.decode(restored));
        assertFalse(value.toString().contains("routing-v1"));
        assertFalse(row.toString().contains("routing-v1"));
    }

    @Test
    void optionalStoreIdRetainsCanonicalV2AndBindsNewSnapshot() {
        String withoutStore = codec.encode(command());
        for (var field : List.of("storeId", "storeCode", "storeName", "merchantCode", "merchantName")) {
            assertFalse(withoutStore.contains("\"" + field + "\""));
        }

        var scoped = command("store");
        String withStore = codec.encode(scoped);
        assertNotEquals(hashes.checksum(withoutStore), hashes.checksum(withStore));
        assertEquals(scoped, codec.decode(stored(withStore, hashes.checksum(withStore))));

        String explicitNull = withStore.replace("\"storeId\":\"store\"", "\"storeId\":null");
        assertNotEquals(withStore, explicitNull);
        assertThrows(CommonException.class, () -> codec.decode(stored(explicitNull, hashes.checksum(explicitNull))));

        var rate = new BigDecimal("0.003000000000000000000000000100");
        String precise = withoutStore.replace("\"rate\":0.003", "\"rate\":" + rate);
        assertNotEquals(withoutStore, precise);
        var restored = codec.decode(stored(precise, hashes.checksum(precise)));
        assertEquals(rate, restored.admittedTerms().terms().fee().rate());
        assertEquals(precise, codec.encode(restored));
    }

    @Test
    void corruptedPayloadOrValidHashWithChangedBindingCannotBeReplayed() {
        String original = codec.encode(command());
        String changed = original.replace("allocation", "foreign-allocation");
        assertNotEquals(original, changed);
        assertThrows(CommonException.class, () -> codec.decode(stored(changed, hashes.checksum(original))));
        assertThrows(CommonException.class, () -> codec.decode(stored(changed, hashes.checksum(changed))));
    }

    @Test
    void unknownFieldsAreRejectedWhileH5StoresOnlyAnOpaquePreparedReference() {
        String original = codec.encode(command());
        String unknown = "{\"unexpected\":true," + original.substring(1);
        assertThrows(CommonException.class, () -> codec.decode(stored(unknown, hashes.checksum(unknown))));
        var value = command();
        String prepared = codec.encode(new PaymentAcceptanceRequest(
                value.paymentId(),
                value.orderId(),
                value.allocationId(),
                value.admissionId(),
                value.payeeMerchantId(),
                value.amountMinor(),
                value.currency(),
                value.requestDigest(),
                value.choice(),
                "synthetic-input",
                value.admittedTerms(),
                value.subject(),
                value.payableUntil()));
        var attached = codec.decode(stored(prepared, hashes.checksum(prepared)));
        assertEquals("synthetic-input", attached.preparedInputRef());
        assertFalse(snapshots.toSnapshot(attached).toString().contains("synthetic-input"));
    }

    @Test
    void reservationPatchDoesNotOverwriteDeadlineVersionAdmissionOrSuccessFacts() {
        var order = new AcquireOrder(
                "order",
                "merchant",
                PaymentAmounts.cnyAmount(10000, "CNY"),
                2000,
                3000,
                1,
                1,
                AcquireOrderState.PENDING,
                LocalDateTime.of(2026, 10, 22, 12, 0),
                UnpaidOrderAction.CLOSE,
                new OrderPaymentPolicy(1, 10000, null, true),
                0,
                7);
        var patch = converter.toReservationPatch(order);
        assertEquals(3000L, patch.getPaymentReservedMinor());
        assertEquals(1, patch.getReservedPaymentCount());
        assertEquals("PENDING", patch.getState());
        assertEquals(7L, patch.getRowVersion());
        assertNull(patch.getDeadlineVersion());
        assertNull(patch.getOrderDueAt());
        assertNull(patch.getAdmissionId());
        assertNull(patch.getPaidAmountMinor());
        assertNull(patch.getSuccessfulPaymentCount());
        assertNull(patch.getPaidAt());
        assertNull(patch.getClosedAt());
        assertNull(patch.getCloseEpoch());
        assertNull(patch.getId());
    }

    @Test
    void storageFormatDoesNotFollowPublicDtoJsonNamesOrTheApiNamingStrategy() {
        var value = command();
        var apiMapper = mapper.rebuild()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .addMixIn(PaymentAcceptanceRequest.class, RenamedAcceptance.class)
                .addMixIn(AdmittedOrderTermsDTO.class, RenamedAdmission.class)
                .build();
        var apiPayload = apiMapper.writeValueAsString(value);
        Assertions.assertTrue(apiPayload.contains("apiPaymentId"));
        Assertions.assertTrue(apiPayload.contains("apiContractId"));
        var independent = new PaymentInitiationCodecImpl(validation.getValidator(), hashes, snapshots);
        var payload = independent.encode(value);
        Assertions.assertTrue(payload.contains("\"format\":\"" + PaymentIntentSnapshot.FORMAT + "\""));
        Assertions.assertTrue(payload.contains("\"paymentId\":\"payment\""));
        Assertions.assertTrue(payload.contains("\"contractId\":\"contract\""));
        assertFalse(payload.contains("apiPaymentId"));
        assertFalse(payload.contains("apiContractId"));
        assertFalse(payload.contains("payment_id"));
        assertFalse(payload.contains("\"choice\""));
        assertEquals(value, independent.decode(stored(payload, hashes.checksum(payload))));
        assertFalse(snapshots.toSnapshot(value).toString().contains("synthetic-input"));
    }

    @Test
    void restorationUsesFrozenStorageValidationInsteadOfCurrentRequestValidation() {
        var value = command();
        var payload = codec.encode(value);
        var currentPublicValidation = Mockito.mock(Validator.class);
        var reader = new PaymentInitiationCodecImpl(currentPublicValidation, hashes, snapshots);
        assertEquals(value, reader.decode(stored(payload, hashes.checksum(payload))));
        Mockito.verifyNoInteractions(currentPublicValidation);
    }

    @Test
    void validChecksumsCannotMakeUnsupportedBareCrossOwnerOrLossySnapshotsReadable() {
        var value = command();
        var payload = codec.encode(value);
        var variants = List.of(
                mapper.writeValueAsString(value),
                payload.replace(PaymentIntentSnapshot.FORMAT, "unsupported.intent.v99"),
                payload.replace(PaymentIntentSnapshot.FORMAT, "pay.payment.intent.v2"),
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
            assertThrows(CommonException.class, () -> codec.decode(stored(invalid, hashes.checksum(invalid))));
        }
    }

    @Test
    void snapshotCopiesEveryFrozenRuleAndKeepsNestedCollectionsImmutable() {
        var original = command();
        var snapshot = snapshots.toSnapshot(original);
        assertEquals(original, snapshots.toAcceptance(snapshot));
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

    abstract static class RenamedAcceptance {
        @JsonProperty("apiPaymentId")
        public abstract String paymentId();
    }

    abstract static class RenamedAdmission {
        @JsonProperty("apiContractId")
        public abstract String contractId();
    }
}
