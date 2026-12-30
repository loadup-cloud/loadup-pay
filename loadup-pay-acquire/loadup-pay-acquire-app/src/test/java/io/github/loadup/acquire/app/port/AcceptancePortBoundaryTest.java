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

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.github.loadup.contracts.commercial.terms.AdmittedOrderTermsDTO;
import io.github.loadup.contracts.payment.PaymentChoiceDTO;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Narrow boundary rule for the Acquire acceptance chain: the app port carries local use-case data,
 * and infrastructure adapts it to the remote payment client.
 */
class AcceptancePortBoundaryTest {
    private static final List<String> REMOTE_CLIENT_PACKAGES = List.of(
            "io.github.loadup.payment.client.",
            "io.github.loadup.limitcenter.client.",
            "io.github.loadup.productcenter.client.",
            "io.github.loadup.merchantcenter.client.",
            "io.github.loadup.realtime.client.");

    @Test
    void theAcceptOperationTakesTheLocalRequestInsteadOfARemoteCommand() {
        List<Method> acceptance = Arrays.stream(PaymentAcceptanceClient.class.getMethods())
                .filter(method -> method.getName().equals("accept"))
                .toList();
        assertEquals(1, acceptance.size());
        var accept = acceptance.getFirst();
        assertEquals(List.of(PaymentAcceptanceRequest.class), List.of(accept.getParameterTypes()));
        assertNoRemoteClientType(accept.getParameterTypes());
        assertNoRemoteClientType(new Class<?>[] {accept.getReturnType()});
    }

    @Test
    void theLocalRequestOnlyCarriesSharedContractsAndJdkTypes() {
        var componentTypes = Arrays.stream(PaymentAcceptanceRequest.class.getRecordComponents())
                .map(RecordComponent::getType)
                .toArray(Class<?>[]::new);
        assertNoRemoteClientType(componentTypes);
        assertTrue(
                Arrays.asList(componentTypes).contains(PaymentChoiceDTO.class)
                        && Arrays.asList(componentTypes).contains(AdmittedOrderTermsDTO.class),
                "shared payment and commercial contract types remain acceptable inputs");
    }

    @Test
    void initiationAndRecoveryCannotDependOnTheRemoteAcceptanceCommand() {
        var application = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("io.github.loadup.acquire.app");
        noClasses()
                .that()
                .resideInAPackage("io.github.loadup.acquire.app..")
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName("io.github.loadup.payment.client.command.PaymentExecuteCommand")
                .because("the HTTP adapter owns the Payment acceptance wire command")
                .check(application);
    }

    private static void assertNoRemoteClientType(Class<?>[] types) {
        for (var type : types) {
            assertFalse(
                    REMOTE_CLIENT_PACKAGES.stream()
                            .anyMatch(pkg -> type.getName().startsWith(pkg)),
                    () -> type.getName() + " must not come from another service client");
        }
    }
}
