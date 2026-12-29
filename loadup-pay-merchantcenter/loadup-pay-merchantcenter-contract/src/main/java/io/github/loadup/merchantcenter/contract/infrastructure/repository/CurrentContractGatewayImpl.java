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
package io.github.loadup.merchantcenter.contract.infrastructure.repository;

import static io.github.loadup.productcenter.client.error.ProductResultCodeEnum.SNAPSHOT_INVALID;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.merchantcenter.contract.app.model.ActivatedLimitPolicy;
import io.github.loadup.merchantcenter.contract.app.port.CurrentContractGateway;
import io.github.loadup.merchantcenter.contract.app.port.PolicyPublicationCodec;
import io.github.loadup.merchantcenter.contract.infrastructure.converter.AdmissionStorageConverter;
import io.github.loadup.merchantcenter.contract.infrastructure.converter.PolicyPublicationStorageConverter;
import io.github.loadup.merchantcenter.contract.infrastructure.dataobject.ContractLimitPublicationDO;
import io.github.loadup.productcenter.app.support.ContractCodec;
import io.github.loadup.productcenter.client.facade.ContractPersistenceFacade;
import io.github.loadup.productcenter.domain.model.ContractRecord;
import io.github.loadup.productcenter.domain.model.ContractStatus;
import io.github.loadup.productcenter.domain.model.MerchantContractRevision;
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
    public Optional<ContractRecord> lockByProduct(String merchant, String scope) {
        return contracts
                .lockByProduct(merchant, scope)
                .map(row -> new ContractRecord(
                        row.id(),
                        row.merchantId(),
                        row.productId(),
                        row.planVersionId(),
                        ContractStatus.valueOf(row.status()),
                        row.generation(),
                        row.activeRevision(),
                        row.requestKey(),
                        row.requestDigest(),
                        row.createdBy(),
                        row.createdAt(),
                        row.updatedAt()));
    }

    @Override
    public MerchantContractRevision snapshot(ContractRecord header) {
        return snapshot(header, header.activeRevision());
    }

    @Override
    public MerchantContractRevision snapshot(ContractRecord header, int revision) {
        var row = contracts.revision(header.id(), revision).orElseThrow(() -> new CommonException(SNAPSHOT_INVALID));
        try {
            var snapshot = codec.read(row.snapshot(), MerchantContractRevision.class);
            if (!snapshot.merchantId().equals(header.merchantId())
                    || !snapshot.productId().equals(header.productId())
                    || !snapshot.contractId().equals(header.id())
                    || snapshot.revision() != revision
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
    public Optional<ActivatedLimitPolicy> publication(MerchantContractRevision snapshot) {
        var row = Optional.ofNullable(queries.sql("""
                                SELECT p.* FROM merchant_limit_publication p
                                WHERE p.contract_id = :contract_id AND p.contract_revision = :contract_revision
                                  AND (p.outbox_event_id IS NOT NULL OR EXISTS (
                                      SELECT 1 FROM merchant_limit_publication owner
                                      WHERE owner.payee_merchant_id = p.payee_merchant_id
                                        AND owner.outbox_event_id IS NOT NULL AND owner.state = 'ACTIVE'
                                        AND owner.publication_schema_version = 1
                                        AND owner.policy_id = p.policy_id AND owner.policy_version = p.policy_version
                                        AND owner.policy_hash = p.policy_hash AND owner.activated_at = p.activated_at
                                  ))
                                """)
                        .param("contract_id", snapshot.contractId())
                        .param("contract_revision", snapshot.revision())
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
            var publication = publicationStorage.toModel(row);
            publication.requireSource(
                    snapshot.contractId(),
                    snapshot.revision(),
                    snapshot.snapshotHash(),
                    snapshot.merchantId(),
                    snapshot.productId());
            publicationCodec.decode(publication);
        } catch (RuntimeException invalid) {
            throw new CommonException(SNAPSHOT_INVALID);
        }
        return Optional.of(converter.toPolicy(row));
    }
}
