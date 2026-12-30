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
package io.github.loadup.merchantcenter.contract.domain.gateway;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.contracts.commercial.error.ContractResultCodeEnum;

/** Signals a contract insert collision that requires request-key reconciliation after rollback. */
public final class RequestKeyConflictException extends CommonException {
    public RequestKeyConflictException() {
        super(ContractResultCodeEnum.CONFLICT);
    }

    public RequestKeyConflictException(Throwable cause) {
        super(ContractResultCodeEnum.CONFLICT, cause);
    }
}
