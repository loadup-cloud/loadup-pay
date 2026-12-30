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
package io.github.loadup.merchantcenter.client.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Store administration and immutable route assignment. Null store denotes the merchant default. */
public final class CollectionsApi {
    private CollectionsApi() {}

    public record Scope(
            @NotBlank @Size(max = 64) String merchantId,
            @NotBlank @Size(max = 64) String productId) {}

    public record Store(
            @NotBlank @Size(max = 64) String merchantId,
            @Size(min = 1, max = 64) String storeId,
            @NotBlank @Size(max = 64) String storeCode,
            @NotBlank @Size(max = 128) String storeName,
            boolean active,
            @PositiveOrZero long rowVersion) {}

    public record Assignment(
            @NotNull @Valid Scope scope,
            @Size(min = 1, max = 64) String storeId,

            @NotBlank @Pattern(regexp = "PROFILE|INHERIT|DISABLED") String mode,

            @Size(min = 1, max = 128) String profileRef,
            @PositiveOrZero long rowVersion) {}

    public record Save(
            @NotNull @Valid Assignment assignment,
            @NotNull @Size(max = 100) List<@NotBlank @Size(max = 128) String> capabilities) {}

    public record Entry(String id, Assignment assignment, boolean staticProduct) {}

    public record Settings(List<Store> stores, List<Entry> entries) {}
}
