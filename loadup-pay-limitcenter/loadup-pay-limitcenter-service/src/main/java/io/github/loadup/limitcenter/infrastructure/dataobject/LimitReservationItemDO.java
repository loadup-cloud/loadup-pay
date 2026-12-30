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
package io.github.loadup.limitcenter.infrastructure.dataobject;

import io.github.loadup.commons.json.ToStringAsJson;
import io.github.loadup.components.database.dataobject.BaseDO;
import org.springframework.data.relational.core.mapping.Table;

/** Persisted reservation amount allocated to a limit bucket. */
@Table("limit_reservation_item")
public class LimitReservationItemDO extends BaseDO {
    private String reservationId;
    private String bucketId;
    private Long reservedValue;
    private Long consumedValue;
    private Long restoredValue;

    public String getReservationId() {
        return reservationId;
    }

    public void setReservationId(String value) {
        reservationId = value;
    }

    public String getBucketId() {
        return bucketId;
    }

    public void setBucketId(String value) {
        bucketId = value;
    }

    public Long getReservedValue() {
        return reservedValue;
    }

    public void setReservedValue(Long value) {
        reservedValue = value;
    }

    public Long getConsumedValue() {
        return consumedValue;
    }

    public void setConsumedValue(Long value) {
        consumedValue = value;
    }

    public Long getRestoredValue() {
        return restoredValue;
    }

    public void setRestoredValue(Long value) {
        restoredValue = value;
    }

    @Override
    public String toString() {
        return ToStringAsJson.reflectionToString(this);
    }
}
