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
package io.github.loadup.merchantcenter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.testcontainers.annotation.ContainerType;
import io.github.loadup.components.testcontainers.annotation.EnableTestContainers;
import io.github.loadup.contracts.commercial.error.ContractResultCodeEnum;
import io.github.loadup.contracts.commercial.plan.ContractCodec;
import io.github.loadup.merchantcenter.client.contract.command.ContractActivateCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractAppendCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractSignCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractStatusCommand;
import io.github.loadup.merchantcenter.client.contract.dto.ValueDTO;
import io.github.loadup.merchantcenter.client.contract.query.ContractResolveQuery;
import io.github.loadup.merchantcenter.contract.app.converter.ContractConverterImpl;
import io.github.loadup.merchantcenter.contract.app.model.ContractMerchantProfile;
import io.github.loadup.merchantcenter.contract.app.port.CurrentContractGateway;
import io.github.loadup.merchantcenter.contract.app.port.MerchantFactsProvider;
import io.github.loadup.merchantcenter.contract.app.service.ContractPersistenceService;
import io.github.loadup.merchantcenter.contract.app.service.ContractResolveService;
import io.github.loadup.merchantcenter.contract.app.service.MerchantContractService;
import io.github.loadup.merchantcenter.contract.app.support.MerchantFacts;
import io.github.loadup.merchantcenter.contract.infrastructure.repository.JdbcCollectionGateway;
import io.github.loadup.merchantcenter.contract.infrastructure.repository.MerchantContractGatewayImpl;
import io.github.loadup.productcenter.app.converter.CatalogConverterImpl;
import io.github.loadup.productcenter.app.service.CatalogService;
import io.github.loadup.productcenter.app.support.CatalogAssembler;
import io.github.loadup.productcenter.app.support.ContractMappingSupport;
import io.github.loadup.productcenter.client.command.CatalogActionCommand;
import io.github.loadup.productcenter.client.command.CatalogSaveCommand;
import io.github.loadup.productcenter.client.dto.CatalogVersionDTO;
import io.github.loadup.productcenter.infrastructure.repository.CatalogGatewayImpl;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.PersistenceExceptionTranslationAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(classes = ContractPersistenceIT.Application.class)
@EnableTestContainers(value = ContainerType.POSTGRESQL, reuse = false)
@ExtendWith(DatabaseResetExtension.class)
class ContractPersistenceIT {
    private final CatalogService catalog;
    private final MerchantContractService contracts;
    private final ContractResolveService runtime;
    private final JdbcTemplate jdbc;

    @Autowired
    ContractPersistenceIT(
            CatalogService catalog,
            MerchantContractService contracts,
            ContractResolveService runtime,
            JdbcTemplate jdbc) {
        this.catalog = catalog;
        this.contracts = contracts;
        this.runtime = runtime;
        this.jdbc = jdbc;
    }

    @BeforeEach
    void cleanUp() {
        jdbc.update("DELETE FROM merchant_contract_revision");
        jdbc.update("DELETE FROM merchant_contract");
        jdbc.update("DELETE FROM product_contract_catalog_version");
    }

    @Test
    void publishedVersionsCannotBeEditedAndMissingReferencesAreRejected() {
        CatalogVersionDTO product = product();
        assertThatThrownBy(() -> catalog.save(
                        new CatalogSaveCommand(
                                product.id(), product.rowVersion(), "PRODUCT", product.code(), 1, product.definition()),
                        "operator"))
                .isInstanceOf(CommonException.class);
        assertThatThrownBy(() -> catalog.save(
                        new CatalogSaveCommand(
                                null,
                                null,
                                "CONDITION_GROUP",
                                "BASIC",
                                1,
                                Map.of("conditionIds", List.of(UUID.randomUUID().toString()))),
                        "operator"))
                .isInstanceOf(CommonException.class);
    }

    @Test
    void staleDraftAndStateGenerationsAreRejected() {
        var draft =
                catalog.save(new CatalogSaveCommand(null, null, "PRODUCT", "SCAN", 1, productDefinition()), "operator");
        var updated = catalog.save(
                new CatalogSaveCommand(draft.id(), draft.rowVersion(), "PRODUCT", "SCAN", 1, productDefinition()),
                "operator");
        assertThatThrownBy(() -> catalog.publish(new CatalogActionCommand(draft.id(), draft.rowVersion()), "operator"))
                .isInstanceOf(CommonException.class);
        assertThat(catalog.publish(new CatalogActionCommand(updated.id(), updated.rowVersion()), "operator")
                        .status())
                .isEqualTo("PUBLISHED");
    }

    @Test
    void signReplaysDurablyAndSuspensionImmediatelyDeniesRuntime() {
        String plan = plan();
        var command = command(plan, "request");
        var signed = contracts.sign(command, "operator");
        assertThat(contracts.sign(command, "operator").id()).isEqualTo(signed.id());
        assertThatThrownBy(() -> contracts.sign(
                        new ContractSignCommand("merchant", "other", plan, "request", Map.of(), null, null),
                        "operator"))
                .isInstanceOf(CommonException.class);
        assertThat(runtime.resolve(new ContractResolveQuery("merchant", productId, "product", Map.of()))
                        .allowed())
                .isTrue();
        var suspended = contracts.changeStatus(
                new ContractStatusCommand(signed.id(), signed.generation(), "SUSPENDED"), "operator");
        assertThat(runtime.resolve(new ContractResolveQuery("merchant", productId, "product", Map.of()))
                        .reason())
                .isEqualTo("SUSPENDED");
        assertThatThrownBy(() -> contracts.changeStatus(
                        new ContractStatusCommand(signed.id(), signed.generation(), "NORMAL"), "operator"))
                .isInstanceOf(CommonException.class);
        var terminated = contracts.changeStatus(
                new ContractStatusCommand(signed.id(), suspended.generation(), "TERMINATED"), "operator");
        assertThatThrownBy(() -> contracts.changeStatus(
                        new ContractStatusCommand(signed.id(), terminated.generation(), "NORMAL"), "operator"))
                .isInstanceOf(CommonException.class);
    }

    @Test
    void concurrentDuplicateSigningReturnsOneCommittedContract() throws Exception {
        String plan = plan();
        var command = command(plan, "concurrent");
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return contracts.sign(command, "operator");
            });
            var second = executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return contracts.sign(command, "operator");
            });
            String id = first.get(30, TimeUnit.SECONDS).id();
            assertThat(second.get(30, TimeUnit.SECONDS).id()).isEqualTo(id);
            assertThat(contracts.sign(command, "operator").id()).isEqualTo(id);
            assertThatThrownBy(() -> contracts.sign(command(plan, "different-request"), "operator"))
                    .isInstanceOfSatisfying(
                            CommonException.class,
                            failure -> assertThat(failure.getResultCode()).isEqualTo(ContractResultCodeEnum.CONFLICT));
            assertThatThrownBy(() -> contracts.sign(
                            new ContractSignCommand("merchant", "other", plan, "concurrent", Map.of(), null, null),
                            "operator"))
                    .isInstanceOfSatisfying(
                            CommonException.class,
                            failure -> assertThat(failure.getResultCode())
                                    .isEqualTo(ContractResultCodeEnum.IDEMPOTENCY_CONFLICT));
            assertThat(contracts.detail(id).id()).isEqualTo(id);
            Long headerCount = jdbc.queryForObject("SELECT COUNT(*) FROM merchant_contract", Long.class);
            Long revisionCount = jdbc.queryForObject("SELECT COUNT(*) FROM merchant_contract_revision", Long.class);
            assertThat(headerCount).isEqualTo(1L);
            assertThat(revisionCount).isEqualTo(1L);
        }
    }

    @Test
    void failedSigningLeavesNoHeaderAndRetirementDoesNotRewriteExistingTerms() {
        String plan = plan();
        var invalid =
                new ContractSignCommand("merchant", productId, plan, "invalid", Map.of("missing", "true"), null, null);
        assertThatThrownBy(() -> contracts.sign(invalid, "operator")).isInstanceOf(CommonException.class);
        var signed = contracts.sign(command(plan, "valid"), "operator");
        var version = catalog.detail(plan);
        catalog.retire(new CatalogActionCommand(plan, version.rowVersion()), "operator");
        assertThat(contracts.detail(signed.id()).snapshotHash()).isEqualTo(signed.snapshotHash());
        assertThat(runtime.resolve(new ContractResolveQuery("merchant", productId, "product", Map.of()))
                        .allowed())
                .isTrue();
    }

    private ContractSignCommand command(String plan, String request) {
        return new ContractSignCommand("merchant", productId, plan, request, Map.of(), null, null);
    }

    private CatalogVersionDTO product() {
        return publish("PRODUCT", "SCAN", productDefinition());
    }

    private String productId;

    private String plan() {
        var product = product();
        productId = product.productId();
        return publish(
                        "SALES_PLAN",
                        "STANDARD",
                        Map.of(
                                "productVersionId",
                                product.id(),
                                "saleStartsAt",
                                Instant.now().minusSeconds(60).toString()))
                .id();
    }

    private CatalogVersionDTO publish(String kind, String code, Map<String, Object> definition) {
        var draft = catalog.save(new CatalogSaveCommand(null, null, kind, code, 1, definition), "operator");
        return catalog.publish(new CatalogActionCommand(draft.id(), draft.rowVersion()), "operator");
    }

    private Map<String, Object> definition;

    private Map<String, Object> productDefinition() {
        if (definition != null) {
            return definition;
        }
        var fee = publish(
                "CONDITION",
                "fee.rate",
                Map.of(
                        "key",
                        "fee.rate",
                        "type",
                        "DECIMAL",
                        "required",
                        true,
                        "defaultValue",
                        "0.005",
                        "minimum",
                        "0.003",
                        "maximum",
                        "0.01",
                        "editableLayers",
                        List.of("SALES_PLAN", "MERCHANT")));
        var group = publish("CONDITION_GROUP", "Pricing", Map.of("conditionIds", List.of(fee.id())));
        return definition = Map.of("capabilityCode", "payment.collect", "groupIds", List.of(group.id()));
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = PersistenceExceptionTranslationAutoConfiguration.class)
    @Import({
        CatalogService.class,
        MerchantContractService.class,
        ContractResolveService.class,
        ContractPersistenceService.class,
        CatalogAssembler.class,
        ContractCodec.class,
        ContractMappingSupport.class,
        MerchantFacts.class,
        ContractConverterImpl.class,
        CatalogConverterImpl.class,
        CatalogGatewayImpl.class,
        JdbcCollectionGateway.class,
        MerchantContractGatewayImpl.class
    })
    static class Application {
        @Bean
        CurrentContractGateway currentContracts() {
            return Mockito.mock(CurrentContractGateway.class);
        }

        @Bean
        MerchantFactsProvider verifiedMerchants() {
            return merchant -> new ContractMerchantProfile(
                    merchant, true, Map.of("merchant.industry", new ValueDTO("STRING", "RETAIL")));
        }
    }

    @Test
    void productIdentitySurvivesCatalogVersions() {
        var first =
                catalog.save(new CatalogSaveCommand(null, null, "PRODUCT", "CODE", 1, productDefinition()), "operator");
        var second =
                catalog.save(new CatalogSaveCommand(null, null, "PRODUCT", "CODE", 2, productDefinition()), "operator");
        assertThat(first.productId()).isNotBlank().isEqualTo(second.productId());
        assertThat(first.id()).isNotEqualTo(second.id());
    }

    @Test
    void activatingAnAppendedVersionPreservesTheOriginalSigningReceipt() {
        var plan = plan();
        var original = command(plan, "original");
        var first = contracts.sign(original, "operator");
        var append = new ContractAppendCommand(first.id(), first.generation(), 1, command(plan, "next"));
        var next = contracts.append(append, "operator");
        assertThat(next.revision()).isEqualTo(2);
        assertThat(contracts.append(append, "operator").snapshotHash()).isEqualTo(next.snapshotHash());
        assertThat(contracts.detail(first.id()).snapshotHash()).isEqualTo(first.snapshotHash());
        var stale = new ContractActivateCommand(first.id(), first.generation(), 1, 2, "stale");
        assertThatThrownBy(() -> contracts.activate(stale, "operator")).isInstanceOf(CommonException.class);
        var activate = new ContractActivateCommand(first.id(), next.generation(), 1, 2, "enable");
        assertThat(contracts.activate(activate, "operator").activeRevision()).isEqualTo(2);
        assertThat(contracts.activate(activate, "operator").revision()).isEqualTo(2);
        assertThat(contracts.detail(first.id()).snapshotHash()).isEqualTo(next.snapshotHash());
        assertThat(contracts.sign(original, "operator").snapshotHash()).isEqualTo(first.snapshotHash());
    }
}
