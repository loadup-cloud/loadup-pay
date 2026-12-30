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
package io.github.loadup.admin.web;

import io.github.loadup.components.runtime.deployment.DeploymentIdentity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnResource(resources = "classpath:static/index.html")
public class AdminUiController {
    private final Resource index = new ClassPathResource("static/index.html");
    private final DeploymentIdentity deployment;

    public AdminUiController(DeploymentIdentity deployment) {
        this.deployment = deployment;
    }

    @GetMapping(
            path = {
                "/",
                "/index.html",
                "/auth/{*page}",
                "/account/{*page}",
                "/forms/{*page}",
                "/workbench",
                "/trades",
                "/merchants",
                "/products",
                "/collections",
                "/users",
                "/roles",
                "/departments",
                "/permissions",
                "/audit",
                "/dictionaries",
                "/notifications",
                "/approval",
                "/files",
                "/transfer"
            },
            produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<Resource> page() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(index);
    }

    @GetMapping(path = "/admin-config.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AdminUiConfig> configuration() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new AdminUiConfig(deployment.code()));
    }

    public record AdminUiConfig(String deploymentCode) {}
}
