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
package io.github.loadup.productcenter.app.support;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.productcenter.app.converter.ContractConverter;
import io.github.loadup.productcenter.client.dto.CatalogDefinitions;
import io.github.loadup.productcenter.client.error.ContractResultCodeEnum;
import io.github.loadup.productcenter.domain.gateway.CatalogGateway;
import io.github.loadup.productcenter.domain.model.CatalogEntry;
import io.github.loadup.productcenter.domain.model.CatalogKind;
import io.github.loadup.productcenter.domain.model.CatalogStatus;
import io.github.loadup.productcenter.domain.model.ComparisonOperator;
import io.github.loadup.productcenter.domain.model.Condition;
import io.github.loadup.productcenter.domain.model.ConditionEvaluator;
import io.github.loadup.productcenter.domain.model.OverridePolicy;
import io.github.loadup.productcenter.domain.model.ParameterDefinition;
import io.github.loadup.productcenter.domain.model.ProductVersion;
import io.github.loadup.productcenter.domain.model.SalesPlanCompiler;
import io.github.loadup.productcenter.domain.model.SalesPlanVersion;
import io.github.loadup.productcenter.domain.model.TypedValue;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Assembles catalog, condition group and sales plan models from stored entries. */
@Component
public class CatalogAssembler {
    private final CatalogGateway gateway;
    private final ContractCodec codec;
    private final ContractConverter converter;

    public CatalogAssembler(CatalogGateway gateway, ContractCodec codec, ContractConverter converter) {
        this.gateway = gateway;
        this.codec = codec;
        this.converter = converter;
    }

    public void validate(CatalogEntry entry, boolean publishing) {
        switch (entry.kind()) {
            case PRODUCT -> product(entry, publishing);
            case PREDICATE -> condition(entry);
            case CONDITION -> parameter(entry);
            case CONDITION_GROUP -> group(entry, publishing);
            case SALES_PLAN -> plan(entry, publishing);
        }
    }

    private CatalogEntry reference(String id, CatalogKind kind, boolean publishing) {
        CatalogEntry entry = (publishing ? gateway.lock(id) : gateway.find(id))
                .orElseThrow(() -> new CommonException(ContractResultCodeEnum.NOT_FOUND));
        if (entry.kind() != kind
                || entry.status() == CatalogStatus.DRAFT
                || publishing && entry.status() != CatalogStatus.PUBLISHED) {
            throw new CommonException(ContractResultCodeEnum.INVALID_CATALOG_REFERENCE);
        }
        return entry;
    }

    private Condition condition(String id, boolean publishing) {
        return id == null || id.isBlank()
                ? Condition.always()
                : condition(reference(id, CatalogKind.PREDICATE, publishing));
    }

    public Condition condition(CatalogEntry entry) {
        var definition = codec.read(entry.content(), CatalogDefinitions.ConditionDefinition.class);
        if (definition.clauses() == null || definition.clauses().size() > 100) {
            throw new CommonException(ContractResultCodeEnum.INVALID_CONDITION_CLAUSES);
        }
        List<Condition> clauses = new ArrayList<>();
        for (var clause : definition.clauses()) {
            if (!clause.field().startsWith("merchant.") && !clause.field().startsWith("transaction.")) {
                throw new CommonException(ContractResultCodeEnum.UNSUPPORTED_FACT_NAMESPACE);
            }
            Condition node;
            if ("EXISTS".equals(clause.kind())) {
                node = new Condition.Exists(clause.field());
            } else if ("COMPARE".equals(clause.kind())) {
                var expected = clause.expected() == null
                        ? List.<TypedValue>of()
                        : clause.expected().stream()
                                .map(v -> ContractMappingSupport.value(clause.valueType(), v))
                                .toList();
                String key = clause.configurationKey() == null
                                || clause.configurationKey().isBlank()
                        ? null
                        : clause.configurationKey();
                node = new Condition.Compare(
                        clause.field(), ComparisonOperator.valueOf(clause.operator()), expected, key);
            } else {
                throw new CommonException(ContractResultCodeEnum.UNKNOWN_CLAUSE_KIND);
            }
            clauses.add(clause.negated() ? new Condition.Not(node) : node);
        }
        Condition condition = switch (definition.mode()) {
            case "ALL" -> new Condition.All(clauses);
            case "ANY" -> new Condition.Any(clauses);
            default -> throw new CommonException(ContractResultCodeEnum.UNKNOWN_CONDITION_MODE);
        };
        new ConditionEvaluator().validate(condition);
        return condition;
    }

    private ParameterDefinition parameter(CatalogEntry entry) {
        var definition = codec.read(entry.content(), CatalogDefinitions.Parameter.class);
        if (!entry.code().equals(definition.key()) || definition.type() == null) {
            throw new CommonException(ContractResultCodeEnum.INVALID_CATALOG_DEFINITION);
        }
        return converter.toParameter(definition);
    }

    private List<ParameterDefinition> group(CatalogEntry entry, boolean publishing) {
        var ids = codec.read(entry.content(), CatalogDefinitions.Group.class).conditionIds();
        requireReferences(ids);
        return ids.stream()
                .map(id -> parameter(reference(id, CatalogKind.CONDITION, publishing)))
                .toList();
    }

    private static void requireReferences(List<String> ids) {
        if (ids == null
                || ids.isEmpty()
                || ids.size() > 256
                || ids.stream().anyMatch(id -> id == null || id.isBlank())
                || ids.stream().distinct().count() != ids.size()) {
            throw new CommonException(ContractResultCodeEnum.INVALID_CATALOG_REFERENCE);
        }
    }

    public ProductVersion product(CatalogEntry entry, boolean publishing) {
        var d = codec.read(entry.content(), CatalogDefinitions.Product.class);
        requireReferences(d.groupIds());
        var parameters = new HashMap<String, ParameterDefinition>();
        for (String groupId : d.groupIds()) {
            for (var field : group(reference(groupId, CatalogKind.CONDITION_GROUP, publishing), publishing)) {
                if (parameters.putIfAbsent(field.key(), field) != null) {
                    throw new CommonException(ContractResultCodeEnum.DUPLICATE_PARAMETER);
                }
                if (parameters.size() > 256) {
                    throw new CommonException(ContractResultCodeEnum.INVALID_PARAMETER_COUNT);
                }
            }
        }
        if (d.defaults() != null) {
            d.defaults().forEach((key, value) -> {
                var field = parameters.get(key);
                if (field == null || value == null) {
                    throw new CommonException(ContractResultCodeEnum.UNKNOWN_OR_NULL_PARAMETER);
                }
                parameters.put(
                        key,
                        new ParameterDefinition(
                                key,
                                field.type(),
                                field.required(),
                                ContractMappingSupport.value(field.type().name(), value),
                                field.minimum(),
                                field.maximum(),
                                field.allowedValues(),
                                field.editableLayers()));
            });
        }
        return new ProductVersion(
                entry.code(),
                entry.version(),
                d.capabilityCode(),
                parameters,
                condition(d.conditionId(), publishing),
                Set.of(),
                Set.of());
    }

    public SalesPlanVersion plan(CatalogEntry entry, boolean publishing) {
        var d = codec.read(entry.content(), CatalogDefinitions.Plan.class);
        var source = reference(d.productVersionId(), CatalogKind.PRODUCT, publishing);
        var product = product(source, publishing);
        Map<String, OverridePolicy> policies = new HashMap<>();
        if (d.merchantPolicies() != null) {
            d.merchantPolicies().forEach((key, policy) -> {
                var field = product.parameters().get(key);
                if (field == null || policy == null) {
                    throw new CommonException(ContractResultCodeEnum.UNKNOWN_POLICY_FIELD);
                }
                policies.put(
                        key,
                        new OverridePolicy(
                                ContractMappingSupport.decimal(policy.minimum()),
                                ContractMappingSupport.decimal(policy.maximum()),
                                ContractMappingSupport.values(field.type().name(), policy.allowedValues())));
            });
        }
        Condition eligibility = condition(d.eligibilityConditionId(), publishing);
        merchantOnly(eligibility);
        return new SalesPlanCompiler()
                .single(
                        entry.code(),
                        entry.version(),
                        product,
                        typedValues(product, d.values()),
                        policies,
                        eligibility,
                        condition(d.usageConditionId(), publishing),
                        d.saleStartsAt(),
                        d.saleEndsAt(),
                        d.maxChannels());
    }

    private void merchantOnly(Condition condition) {
        switch (condition) {
            case Condition.All all -> all.children().forEach(this::merchantOnly);
            case Condition.Any any -> any.children().forEach(this::merchantOnly);
            case Condition.Not not -> merchantOnly(not.child());
            case Condition.Exists exists -> {
                if (!exists.field().startsWith("merchant.")) {
                    throw new CommonException(ContractResultCodeEnum.ELIGIBILITY_REQUIRES_MERCHANT_FACTS);
                }
            }
            case Condition.Compare compare -> {
                if (!compare.field().startsWith("merchant.")) {
                    throw new CommonException(ContractResultCodeEnum.ELIGIBILITY_REQUIRES_MERCHANT_FACTS);
                }
            }
        }
    }

    public static Map<String, TypedValue> typedValues(ProductVersion product, Map<String, String> input) {
        Map<String, TypedValue> result = new HashMap<>();
        if (input == null) {
            return Map.of();
        }
        input.forEach((field, value) -> {
            ParameterDefinition parameter = product.parameters().get(field);
            if (parameter == null || value == null) {
                throw new CommonException(ContractResultCodeEnum.UNKNOWN_OR_NULL_PARAMETER);
            }
            result.put(field, ContractMappingSupport.value(parameter.type().name(), value));
        });
        return Map.copyOf(result);
    }
}
