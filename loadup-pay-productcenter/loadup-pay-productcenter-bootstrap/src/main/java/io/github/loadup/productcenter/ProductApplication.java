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
package io.github.loadup.productcenter;

import io.github.loadup.productcenter.adapter.web.ContractController;
import io.github.loadup.productcenter.adapter.web.PlanController;
import io.github.loadup.productcenter.app.converter.ContractConverterImpl;
import io.github.loadup.productcenter.app.service.CatalogService;
import io.github.loadup.productcenter.app.support.CatalogAssembler;
import io.github.loadup.productcenter.app.support.ContractCodec;
import io.github.loadup.productcenter.app.support.ContractMappingSupport;
import io.github.loadup.productcenter.infrastructure.repository.CatalogGatewayImpl;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

/** Bootstrap entry point for the product center service. */
@SpringBootApplication(scanBasePackages = "io.github.loadup.productcenter.bootstrap")
@Import({
    CatalogGatewayImpl.class,
    CatalogService.class,
    CatalogAssembler.class,
    ContractController.class,
    PlanController.class,
    ContractMappingSupport.class,
    ContractCodec.class,
    ContractConverterImpl.class
})
public class ProductApplication {
    public static void main(String[] args) {
        SpringApplication.run(ProductApplication.class, args);
    }
}
