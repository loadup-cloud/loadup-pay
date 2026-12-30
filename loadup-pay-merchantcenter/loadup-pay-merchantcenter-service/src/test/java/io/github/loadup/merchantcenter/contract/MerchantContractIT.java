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
import io.github.loadup.contracts.commercial.plan.ContractCodec;
import io.github.loadup.merchantcenter.app.converter.MerchantConverterImpl;
import io.github.loadup.merchantcenter.app.service.MerchantQueryService;
import io.github.loadup.merchantcenter.app.service.MerchantService;
import io.github.loadup.merchantcenter.client.command.MerchantCreateCommand;
import io.github.loadup.merchantcenter.client.command.MerchantStatusCommand;
import io.github.loadup.merchantcenter.client.command.MerchantUpdateCommand;
import io.github.loadup.merchantcenter.client.contract.command.ContractSignCommand;
import io.github.loadup.merchantcenter.client.contract.dto.ValueDTO;
import io.github.loadup.merchantcenter.client.contract.query.ContractResolveQuery;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Assignment;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Save;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Scope;
import io.github.loadup.merchantcenter.client.dto.CollectionsApi.Store;
import io.github.loadup.merchantcenter.client.facade.MerchantQueryFacade;
import io.github.loadup.merchantcenter.client.query.MerchantPageQuery;
import io.github.loadup.merchantcenter.contract.app.converter.ContractConverterImpl;
import io.github.loadup.merchantcenter.contract.app.model.ContractMerchantProfile;
import io.github.loadup.merchantcenter.contract.app.port.CollectionGateway;
import io.github.loadup.merchantcenter.contract.app.port.CurrentContractGateway;
import io.github.loadup.merchantcenter.contract.app.port.MerchantFactsProvider;
import io.github.loadup.merchantcenter.contract.app.service.ContractPersistenceService;
import io.github.loadup.merchantcenter.contract.app.service.ContractResolveService;
import io.github.loadup.merchantcenter.contract.app.service.MerchantContractService;
import io.github.loadup.merchantcenter.contract.app.support.MerchantFacts;
import io.github.loadup.merchantcenter.contract.infrastructure.repository.JdbcCollectionGateway;
import io.github.loadup.merchantcenter.contract.infrastructure.repository.MerchantContractGatewayImpl;
import io.github.loadup.merchantcenter.infrastructure.converter.MerchantStorageConverterImpl;
import io.github.loadup.merchantcenter.infrastructure.repository.MerchantGatewayImpl;
import io.github.loadup.productcenter.app.converter.CatalogConverterImpl;
import io.github.loadup.productcenter.app.service.CatalogService;
import io.github.loadup.productcenter.app.support.CatalogAssembler;
import io.github.loadup.productcenter.app.support.ContractMappingSupport;
import io.github.loadup.productcenter.client.command.CatalogActionCommand;
import io.github.loadup.productcenter.client.command.CatalogSaveCommand;
import io.github.loadup.productcenter.infrastructure.repository.CatalogGatewayImpl;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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

@SpringBootTest(classes = MerchantContractIT.Application.class)
@EnableTestContainers(value = ContainerType.POSTGRESQL, reuse = false)
@ExtendWith(DatabaseResetExtension.class)
class MerchantContractIT {
    private final MerchantService merchants;
    private final MerchantQueryFacade lookup;
    private final MerchantFactsProvider facts;
    private final CatalogService catalog;
    private final MerchantContractService contracts;
    private final ContractResolveService runtime;

    @Autowired
    MerchantContractIT(
            MerchantService merchants,
            MerchantQueryFacade lookup,
            MerchantFactsProvider facts,
            CatalogService catalog,
            MerchantContractService contracts,
            ContractResolveService runtime) {
        this.merchants = merchants;
        this.lookup = lookup;
        this.facts = facts;
        this.catalog = catalog;
        this.contracts = contracts;
        this.runtime = runtime;
    }

    @Test
    void merchantCrudEnforcesUniqueCodeAndOptimisticVersion() {
        var created = merchants.create(command(), "operator");
        assertThatThrownBy(() -> merchants.create(command(), "operator")).isInstanceOf(CommonException.class);
        var updated = merchants.update(
                new MerchantUpdateCommand(
                        created.id(),
                        created.rowVersion(),
                        "M001",
                        "Updated",
                        null,
                        null,
                        "ENTERPRISE",
                        "SERVICES",
                        "CN",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null),
                "operator");
        assertThat(updated.contactPhone()).isEqualTo("13800138000");
        assertThat(facts.load(created.id()).facts().get("merchant.industry").value())
                .isEqualTo("SERVICES");
        assertThatThrownBy(() -> merchants.changeStatus(
                        new MerchantStatusCommand(created.id(), created.rowVersion(), "INACTIVE"), "operator"))
                .isInstanceOf(CommonException.class);
        assertThat(merchants
                        .page(new MerchantPageQuery(null, null, null, null, null, null, null, null, null, null, 1, 20))
                        .getPageInfo()
                        .totalCount())
                .isEqualTo(1);
        assertThat(lookup.find(created.id())).isPresent();
    }

    @Test
    void contractUsesPersistedIndustryAndDisabledMerchantIsRejected() {
        var merchant = merchants.create(command(), "operator");
        String plan = plan();
        var sign = new ContractSignCommand(merchant.id(), productId, plan, "request", Map.of(), null, null);
        var signed = contracts.sign(sign, "operator");
        var query = new ContractResolveQuery(merchant.id(), productId, "product", Map.of());
        assertThat(runtime.resolve(query).allowed()).isTrue();
        var inactive = merchants.changeStatus(
                new MerchantStatusCommand(merchant.id(), merchant.rowVersion(), "INACTIVE"), "operator");
        assertThatThrownBy(() -> contracts.preview(
                        new ContractSignCommand(merchant.id(), "second", plan, "second", Map.of(), null, null),
                        "operator"))
                .isInstanceOf(CommonException.class);
        assertThatThrownBy(() -> runtime.resolve(query)).isInstanceOf(CommonException.class);
        assertThat(contracts.sign(sign, "operator").id()).isEqualTo(signed.id());
        var active = merchants.changeStatus(
                new MerchantStatusCommand(merchant.id(), inactive.rowVersion(), "ACTIVE"), "operator");
        assertThat(runtime.resolve(query).allowed()).isTrue();
        merchants.update(
                new MerchantUpdateCommand(
                        merchant.id(),
                        active.rowVersion(),
                        "M001",
                        "Retail",
                        null,
                        null,
                        "ENTERPRISE",
                        "SERVICES",
                        "CN",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null),
                "operator");
        assertThat(runtime.resolve(query).allowed()).isFalse();
        assertThat(contracts.detail(signed.id()).snapshotHash()).isEqualTo(signed.snapshotHash());
    }

    private MerchantCreateCommand command() {
        return new MerchantCreateCommand(
                "M001",
                "Retail",
                null,
                null,
                "ENTERPRISE",
                "RETAIL",
                "CN",
                null,
                null,
                "Address",
                "REG001",
                "Contact",
                "13800138000",
                "test@example.com");
    }

    private String publish(String kind, String code, Map<String, Object> definition) {
        var draft = catalog.save(new CatalogSaveCommand(null, null, kind, code, 1, definition), "operator");
        return catalog.publish(new CatalogActionCommand(draft.id(), draft.rowVersion()), "operator")
                .id();
    }

    private String productId;

    private String plan() {
        String rule = publish(
                "PREDICATE",
                "RETAIL_ONLY",
                Map.of(
                        "mode",
                        "ALL",
                        "clauses",
                        List.of(Map.of(
                                "kind",
                                "COMPARE",
                                "negated",
                                false,
                                "field",
                                "merchant.industry",
                                "operator",
                                "EQ",
                                "valueType",
                                "STRING",
                                "expected",
                                List.of("RETAIL")))));
        var condition = publish(
                "CONDITION",
                "refund.enabled",
                Map.of("key", "refund.enabled", "type", "BOOLEAN", "defaultValue", "true"));
        var group = publish("CONDITION_GROUP", "Refund", Map.of("conditionIds", List.of(condition)));
        String product = publish(
                "PRODUCT",
                "SCAN",
                Map.of("capabilityCode", "payment.collect", "groupIds", List.of(group), "conditionId", rule));
        productId = catalog.detail(product).productId();
        return publish(
                "SALES_PLAN",
                "STANDARD",
                Map.of(
                        "productVersionId",
                        product,
                        "eligibilityConditionId",
                        rule,
                        "saleStartsAt",
                        Instant.now().minusSeconds(60).toString()));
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
        MerchantContractGatewayImpl.class,
        MerchantService.class,
        MerchantQueryService.class,
        MerchantConverterImpl.class,
        MerchantGatewayImpl.class,
        MerchantStorageConverterImpl.class
    })
    static class Application {
        @Bean
        CurrentContractGateway currentContracts() {
            return Mockito.mock(CurrentContractGateway.class);
        }

        @Bean
        MerchantFactsProvider merchantFacts(MerchantQueryFacade lookup) {
            return id -> lookup.find(id)
                    .map(profile -> new ContractMerchantProfile(
                            profile.id(),
                            profile.active(),
                            Map.of(
                                    "merchant.code", new ValueDTO("STRING", profile.merchantCode()),
                                    "merchant.type", new ValueDTO("STRING", profile.type()),
                                    "merchant.industry", new ValueDTO("STRING", profile.industry()),
                                    "merchant.country", new ValueDTO("STRING", profile.country()))))
                    .orElse(null);
        }
    }

    @Test
    void storesInheritOverrideAndDisableWithoutChangingPayee(@Autowired CollectionGateway collections) {
        var merchant = merchants.create(command(), "operator");
        String plan = plan();
        contracts.sign(
                new ContractSignCommand(merchant.id(), productId, plan, "request", Map.of(), null, null), "operator");
        var scope = new Scope(merchant.id(), productId);
        var store = collections.save(new Store(merchant.id(), null, "A", "First", true, 0));
        var other = collections.save(new Store(merchant.id(), null, "B", "Second", true, 0));
        var methods = List.of("WECHAT/DIRECT/H5");
        collections.assign(new Save(new Assignment(scope, null, "PROFILE", "common", 0), methods));
        var override = new Save(new Assignment(scope, store.storeId(), "PROFILE", "special", 0), methods);
        var first = collections.assign(override);
        assertThatThrownBy(() -> collections.assign(override)).isInstanceOf(CommonException.class);
        assertThat(collections
                        .resolve(merchant.id(), productId, store.storeId())
                        .profileRef())
                .isEqualTo("special");
        assertThat(collections
                        .resolve(merchant.id(), productId, other.storeId())
                        .profileRef())
                .isEqualTo("common");
        assertThat(collections.resolve("another", productId, store.storeId()).disabled())
                .isTrue();
        var disabled =
                collections.assign(new Save(new Assignment(scope, store.storeId(), "DISABLED", null, 1), List.of()));
        assertThat(disabled.id()).isEqualTo(first.id());
        assertThat(collections
                        .resolve(merchant.id(), productId, store.storeId())
                        .disabled())
                .isTrue();
        collections.save(new Store(merchant.id(), other.storeId(), "B", "Second", false, other.rowVersion()));
        assertThat(collections
                        .resolve(merchant.id(), productId, other.storeId())
                        .disabled())
                .isTrue();
    }

    @Test
    void combinedMerchantFiltersUseTheSamePredicateForRowsAndCount() {
        var merchant = merchants.create(command(), "operator");
        var result = merchants.page(new MerchantPageQuery(
                merchant.id(), null, "ENTERPRISE", "RETAIL", "CN", null, null, "M001", "eta", "ACTIVE", 1, 10));
        assertThat(result.getPageInfo().totalCount()).isEqualTo(1);
        assertThat(merchants
                        .page(new MerchantPageQuery(null, null, null, null, null, null, null, "M001", "%", null, 1, 10))
                        .getPageInfo()
                        .totalCount())
                .isZero();
        assertThat(merchants
                        .page(new MerchantPageQuery(
                                null, null, null, null, null, null, null, "M001", "Retail", "INACTIVE", 1, 10))
                        .getPageInfo()
                        .totalCount())
                .isZero();
    }
}
