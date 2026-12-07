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
package io.github.loadup.payment.infrastructure.dataobject;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.components.database.dataobject.BaseDO;
import org.springframework.data.relational.core.mapping.Table;

/** Persisted receipt for one payment control mutation, used for idempotent replay. */
@Table("payment_control_receipt")
public class PaymentControlReceiptDO extends BaseDO {
    private String kind;
    private String targetId;
    private String orderId;
    private String payeeMerchantId;
    private String callerServiceId;
    private String requestKey;
    private String requestDigest;
    private Long requestedEpoch;
    private String reasonCode;
    private String noCollectionEvidenceId;

    public String getKind() {
        return kind;
    }

    public void setKind(String value) {
        kind = value;
    }

    public String getTargetId() {
        return targetId;
    }

    public void setTargetId(String value) {
        targetId = value;
    }

    public String getOrderId() {
        return orderId;
    }

    public void setOrderId(String value) {
        orderId = value;
    }

    public String getPayeeMerchantId() {
        return payeeMerchantId;
    }

    public void setPayeeMerchantId(String value) {
        payeeMerchantId = value;
    }

    public String getCallerServiceId() {
        return callerServiceId;
    }

    public void setCallerServiceId(String value) {
        callerServiceId = value;
    }

    public String getRequestKey() {
        return requestKey;
    }

    public void setRequestKey(String value) {
        requestKey = value;
    }

    public String getRequestDigest() {
        return requestDigest;
    }

    public void setRequestDigest(String value) {
        requestDigest = value;
    }

    public Long getRequestedEpoch() {
        return requestedEpoch;
    }

    public void setRequestedEpoch(Long value) {
        requestedEpoch = value;
    }

    public String getReasonCode() {
        return reasonCode;
    }

    public void setReasonCode(String value) {
        reasonCode = value;
    }

    public String getNoCollectionEvidenceId() {
        return noCollectionEvidenceId;
    }

    public void setNoCollectionEvidenceId(String value) {
        noCollectionEvidenceId = value;
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
