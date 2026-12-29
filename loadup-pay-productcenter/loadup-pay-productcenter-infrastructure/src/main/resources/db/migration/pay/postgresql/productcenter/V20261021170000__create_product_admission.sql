-- PostgreSQL initial schema; all historical changes are folded into the table definitions.

CREATE TABLE product_order_admission
(
    id                    VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at            TIMESTAMP(6)             NOT NULL,
    updated_at            TIMESTAMP(6)             NOT NULL,
    order_id              VARCHAR(64) COLLATE "C"  NOT NULL,
    payee_merchant_id     VARCHAR(64) COLLATE "C"  NOT NULL,
    product_id     VARCHAR(64) COLLATE "C" NOT NULL,
    request_digest        VARCHAR(64) COLLATE "C"  NOT NULL,
    amount_minor          BIGINT                   NOT NULL,
    currency              VARCHAR(3) COLLATE "C"   NOT NULL,
    requested_due_at      TIMESTAMP(6)             NULL,
    caller_scope_hash     VARCHAR(64) COLLATE "C"  NOT NULL,
    contract_id           VARCHAR(64) COLLATE "C"  NULL,
    contract_revision     INT                      NULL,
    contract_generation   BIGINT                   NULL,
    merchant_fact_version BIGINT                   NOT NULL DEFAULT 0,
    authorization_version BIGINT                   NOT NULL DEFAULT 0,
    state                 VARCHAR(32) COLLATE "C"  NOT NULL,
    reason_code           VARCHAR(64) COLLATE "C"  NOT NULL,
    admitted_at           TIMESTAMP(6)             NULL,
    materialize_before    TIMESTAMP(6)             NULL,
    snapshot_hash         VARCHAR(128) COLLATE "C" NULL,
    compiled_terms_hash   VARCHAR(64) COLLATE "C"  NULL,
    compiled_terms        TEXT                     NULL,
    CONSTRAINT pk_product_order_admission PRIMARY KEY (id),
    CONSTRAINT ck_product_order_admission_amount_minor CHECK (amount_minor > 0 AND currency = 'CNY'),
    CONSTRAINT ck_product_order_admission_merchant_fact_version CHECK (merchant_fact_version >= 0 AND authorization_version >= 0),
    CONSTRAINT ck_product_order_admission_state CHECK (state IN ('INIT', 'ADMITTED', 'DENIED')),
    CONSTRAINT ck_product_order_admission_contract
        CHECK ((state = 'ADMITTED' AND contract_id IS NOT NULL AND contract_revision IS NOT NULL AND contract_revision > 0
        AND contract_generation IS NOT NULL AND contract_generation > 0 AND snapshot_hash IS NOT NULL AND
            compiled_terms_hash IS NOT NULL
        AND compiled_terms IS NOT NULL AND admitted_at IS NOT NULL AND materialize_before IS NOT NULL
        AND materialize_before > admitted_at)
        OR (state IN ('INIT', 'DENIED') AND contract_id IS NULL AND contract_revision IS NULL
            AND contract_generation IS NULL AND snapshot_hash IS NULL AND compiled_terms_hash IS NULL
            AND compiled_terms IS NULL AND admitted_at IS NULL AND materialize_before IS NULL))
);

CREATE UNIQUE INDEX uk_product_order_admission_order ON product_order_admission (order_id);

CREATE INDEX ix_product_order_admission_contract ON product_order_admission (contract_id, created_at, id);

CREATE TABLE product_contract_limit_publication
(
    id                         VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at                 TIMESTAMP(6)             NOT NULL,
    updated_at                 TIMESTAMP(6)             NOT NULL,
    contract_id                VARCHAR(64) COLLATE "C"  NOT NULL,
    contract_revision          INT                      NOT NULL,
    policy_id                  VARCHAR(64) COLLATE "C"  NOT NULL,
    policy_version             INT                      NOT NULL,
    policy_hash                VARCHAR(64) COLLATE "C"  NOT NULL,
    state                      VARCHAR(32) COLLATE "C"  NOT NULL,
    activated_at               TIMESTAMP(6)             NULL,
    row_version                BIGINT                   NOT NULL DEFAULT 0,
    CONSTRAINT pk_product_contract_limit_publication PRIMARY KEY (id),
    CONSTRAINT ck_product_contract_limit_publication_contract_revision CHECK (contract_revision > 0 AND policy_version > 0 AND row_version >= 0),
    CONSTRAINT ck_product_contract_limit_publication_state CHECK (state IN ('INIT', 'PUBLISHING', 'ACTIVE', 'FAILED')),
    CONSTRAINT ck_product_contract_limit_publication_activation CHECK (state <> 'ACTIVE' OR activated_at IS NOT NULL),
    payee_merchant_id          VARCHAR(64) COLLATE "C"  NULL,
    product_id          VARCHAR(64) COLLATE "C" NULL,
    snapshot_hash              VARCHAR(128) COLLATE "C" NULL,
    activation_payload         TEXT                     NULL,
    outbox_event_id            VARCHAR(64) COLLATE "C"  NULL,
    requested_at               TIMESTAMP(6)             NULL,
    publication_schema_version INT                      NOT NULL DEFAULT 0,
    CONSTRAINT ck_product_contract_limit_publication_schema_version CHECK (publication_schema_version IN (0, 1)),
    CONSTRAINT ck_product_contract_limit_publication_schema_payload CHECK (publication_schema_version = 0 OR (
        publication_schema_version = 1 AND payee_merchant_id IS NOT NULL AND product_id IS NOT NULL
            AND snapshot_hash IS NOT NULL AND activation_payload IS NOT NULL AND requested_at IS NOT NULL
            AND contract_revision > 0 AND policy_version = 1
            AND ((state = 'INIT' AND outbox_event_id IS NULL AND activated_at IS NULL)
            OR (state = 'PUBLISHING' AND outbox_event_id IS NOT NULL AND activated_at IS NULL)
            OR (state = 'ACTIVE' AND activated_at IS NOT NULL))))
);

CREATE UNIQUE INDEX uk_product_contract_limit_publication_contract_revision
    ON product_contract_limit_publication (contract_id, contract_revision);

CREATE UNIQUE INDEX uk_product_contract_limit_publication_policy_version
    ON product_contract_limit_publication (policy_id, policy_version) WHERE state <> 'ACTIVE' OR outbox_event_id IS NOT NULL;

CREATE UNIQUE INDEX uk_product_contract_limit_publication_initial_policy_merchant ON product_contract_limit_publication (payee_merchant_id) WHERE state <> 'ACTIVE' OR outbox_event_id IS NOT NULL;

CREATE UNIQUE INDEX uk_product_contract_limit_publication_outbox ON product_contract_limit_publication (outbox_event_id);
