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
package io.github.loadup.productcenter.infrastructure.repository;

import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.productcenter.app.model.ActivatedLimitPolicy;
import io.github.loadup.productcenter.app.port.CurrentContractGateway;
import io.github.loadup.productcenter.app.port.PolicyPublicationCodec;
import io.github.loadup.productcenter.app.support.ContractCodec;
import io.github.loadup.productcenter.client.facade.ContractPersistenceFacade;
import io.github.loadup.productcenter.domain.model.ContractRecord;
import io.github.loadup.productcenter.domain.model.ContractStatus;
import io.github.loadup.productcenter.domain.model.MerchantContractRevision;
import io.github.loadup.productcenter.infrastructure.converter.AdmissionStorageConverter;
import io.github.loadup.productcenter.infrastructure.converter.PolicyPublicationStorageConverter;
import io.github.loadup.productcenter.infrastructure.dataobject.ContractLimitPublicationDO;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** JDBC-backed implementation of the current contract gateway. */
@Repository
public class CurrentContractGatewayImpl implements CurrentContractGateway {
    private final JdbcClient queries;
    private final ContractPersistenceFacade contracts;
    private final AdmissionStorageConverter converter;
    private final ContractCodec codec;
    private final PolicyPublicationStorageConverter publicationStorage;
    private final PolicyPublicationCodec publicationCodec;

    public CurrentContractGatewayImpl(
            ContractPersistenceFacade contracts,
            JdbcClient queries,
            AdmissionStorageConverter converter,
            ContractCodec codec,
            PolicyPublicationStorageConverter publicationStorage,
            PolicyPublicationCodec publicationCodec) {
        this.contracts = contracts;
        this.queries = queries;

        this.converter = converter;
        this.codec = codec;
        this.publicationStorage = publicationStorage;
        this.publicationCodec = publicationCodec;
    }

    @Override
    public Optional<ContractRecord> lockByScope(String merchant, String scope) {
        return contracts
                .lockByScope(merchant, scope)
                .map(row -> new ContractRecord(
                        row.id(),
                        row.merchantId(),
                        row.scopeKey(),
                        row.planVersionId(),
                        ContractStatus.valueOf(row.status()),
                        row.generation(),
                        row.requestKey(),
                        row.requestDigest(),
                        row.createdBy(),
                        row.createdAt(),
                        row.updatedAt()));
    }

    @Override
    public MerchantContractRevision snapshot(ContractRecord header) {
        // The reused framework currently signs immutable revision 1; reject inconsistent storage
        // explicitly.
        var row = contracts.revision(header.id(), 1).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        try {
            var snapshot = codec.read(row.snapshot(), MerchantContractRevision.class);
            if (!snapshot.merchantId().equals(header.merchantId())
                    || !snapshot.scopeKey().equals(header.scopeKey())
                    || !snapshot.contractId().equals(header.id())
                    || snapshot.revision() != row.revision()
                    || !snapshot.snapshotHash().equals(row.snapshotHash())) {
                throw new CommonException(SNAPSHOT_INVALID);
            }
            return snapshot;
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
    }

    @Override
    public Optional<ActivatedLimitPolicy> publication(String contract, int revision) {
        var row = Optional.ofNullable(queries.sql("""
                                SELECT * FROM contract_limit_publication
                                WHERE deleted = FALSE AND contract_id = :contract_id AND contract_revision = :contract_revision
                                """)
                        .param("contract_id", contract)
                        .param("contract_revision", revision)
                        .query(ContractLimitPublicationDO.class)
                        .optional()
                        .orElse(null))
                .orElse(null);
        // Legacy rows without a frozen v1 source/Outbox binding are not trusted activation receipts.
        if (row == null
                || !Integer.valueOf(1).equals(row.getPublicationSchemaVersion())
                || !"ACTIVE".equals(row.getState())) {
            return Optional.empty();
        }
        try {
            publicationCodec.decode(publicationStorage.toModel(row));
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return Optional.of(converter.toPolicy(row));
    }
}
