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
package io.github.loadup.merchantcenter.domain.model;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.commons.masking.MaskType;
import io.github.loadup.commons.masking.Masked;
import io.github.loadup.merchantcenter.client.error.MerchantResultCodeEnum;
import java.net.URI;
import java.util.Objects;

/**
 * Basic merchant information.
 *
 * @param merchantCode merchant code
 * @param name merchant name
 * @param shortName short name
 * @param type merchant type
 * @param industry industry
 * @param country ISO 3166-1 alpha-2 country code
 * @param province province
 * @param city city
 * @param address full address
 * @param registrationNo business registration number
 * @param contactName contact name
 * @param contactPhone contact phone number
 * @param contactEmail contact email
 */
public record MerchantBasicInfo(
        String merchantCode,
        String name,
        String shortName,
        String logoUrl,
        MerchantType type,
        String industry,
        String country,
        String province,
        String city,
        @Masked(MaskType.FULL) String address,
        @Masked(MaskType.FULL) String registrationNo,
        @Masked(MaskType.NAME) String contactName,
        @Masked(MaskType.PHONE) String contactPhone,
        @Masked(MaskType.EMAIL) String contactEmail) {
    public MerchantBasicInfo {
        for (String value : new String[] {merchantCode, name, industry, country}) {
            if (value == null || value.isBlank()) {
                throw new CommonException(MerchantResultCodeEnum.REQUIRED_MERCHANT_FIELD_MISSING);
            }
        }
        Objects.requireNonNull(type, "Merchant type");
        if (!merchantCode.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")
                || !industry.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")
                || !country.matches("[A-Z]{2}")) {
            throw new CommonException(MerchantResultCodeEnum.INVALID_MERCHANT_CLASSIFICATION);
        }
        bounded(merchantCode, 64);
        bounded(name, 200);
        bounded(shortName, 100);
        bounded(logoUrl, 512);
        if (logoUrl != null && !logoUrl.isEmpty()) {
            try {
                var uri = URI.create(logoUrl);
                if (!"https".equals(uri.getScheme())
                        || uri.getHost() == null
                        || uri.getRawUserInfo() != null
                        || uri.getRawFragment() != null
                        || uri.getRawQuery() != null) {
                    throw new CommonException(MerchantResultCodeEnum.INVALID_MERCHANT_FIELD);
                }
            } catch (IllegalArgumentException failure) {
                throw new CommonException(MerchantResultCodeEnum.INVALID_MERCHANT_FIELD, failure);
            }
        }
        bounded(industry, 64);
        bounded(country, 2);
        bounded(province, 64);
        bounded(city, 64);
        bounded(address, 500);
        bounded(registrationNo, 64);
        bounded(contactName, 100);
        bounded(contactPhone, 32);
        bounded(contactEmail, 200);

        if (contactPhone != null && !contactPhone.isEmpty() && !contactPhone.matches("\\+?[0-9]{8,15}")) {
            throw new CommonException(MerchantResultCodeEnum.INVALID_CONTACT_PHONE);
        }
        if (contactEmail != null && !contactEmail.isEmpty() && !contactEmail.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@.]+")) {
            throw new CommonException(MerchantResultCodeEnum.INVALID_CONTACT_EMAIL);
        }
    }

    private static void bounded(String value, int max) {
        if (value != null && (value.length() > max || value.codePoints().anyMatch(Character::isISOControl))) {
            throw new CommonException(MerchantResultCodeEnum.INVALID_MERCHANT_FIELD);
        }
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
