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
package io.github.loadup.merchantcenter.contract.infrastructure.dataobject;

import io.github.loadup.components.database.dataobject.BaseDO;
import java.time.LocalDateTime;
import org.springframework.data.relational.core.mapping.Table;

/** Persisted merchant contract header row. */
@Table("merchant_contract")
public class MerchantContractRow extends BaseDO {
    private String merchantId;
    private String productId;
    private String planVersionId;
    private String status;
    private long generation;
    private String requestKey;
    private String requestDigest;
    private String createdBy;

    public MerchantContractRow() {}

    public MerchantContractRow(
            String id,
            String merchantId,
            String productId,
            String planVersionId,
            String status,
            long generation,
            String requestKey,
            String requestDigest,
            String createdBy,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
        setId(id);
        this.merchantId = merchantId;
        this.productId = productId;
        this.planVersionId = planVersionId;
        this.status = status;
        this.generation = generation;
        this.requestKey = requestKey;
        this.requestDigest = requestDigest;
        this.createdBy = createdBy;
        setCreatedAt(createdAt);
        setUpdatedAt(updatedAt);
    }

    public String getMerchantId() {
        return merchantId;
    }

    public void setMerchantId(String value) {
        this.merchantId = value;
    }

    public String getProductId() {
        return productId;
    }

    public void setProductId(String value) {
        this.productId = value;
    }

    public String getPlanVersionId() {
        return planVersionId;
    }

    public void setPlanVersionId(String value) {
        this.planVersionId = value;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String value) {
        this.status = value;
    }

    public long getGeneration() {
        return generation;
    }

    public void setGeneration(long value) {
        this.generation = value;
    }

    public String getRequestKey() {
        return requestKey;
    }

    public void setRequestKey(String value) {
        this.requestKey = value;
    }

    public String getRequestDigest() {
        return requestDigest;
    }

    public void setRequestDigest(String value) {
        this.requestDigest = value;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(String value) {
        this.createdBy = value;
    }

    private int activeRevision;

    public int getActiveRevision() {
        return activeRevision;
    }

    public void setActiveRevision(int value) {
        this.activeRevision = value;
    }
}
