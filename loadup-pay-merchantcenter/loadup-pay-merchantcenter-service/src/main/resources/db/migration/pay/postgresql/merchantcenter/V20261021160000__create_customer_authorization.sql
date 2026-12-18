-- Customer-owned tables. Framework components own merchant_profile, global_unique and sequence allocation.
-- Tenant identity selects the PostgreSQL schema; business tables do not carry a tenant column.

CREATE TABLE merchant_relationship
(
    id                 VARCHAR(64) COLLATE "C" NOT NULL,
    created_at         TIMESTAMP(6)            NOT NULL,
    updated_at         TIMESTAMP(6)            NOT NULL,
    parent_merchant_id VARCHAR(64) COLLATE "C" NOT NULL,
    child_merchant_id  VARCHAR(64) COLLATE "C" NOT NULL,
    relation_type      VARCHAR(24) COLLATE "C" NOT NULL,
    state              VARCHAR(32) COLLATE "C" NOT NULL,
    valid_from         TIMESTAMP(6)            NOT NULL,
    valid_to           TIMESTAMP(6)            NULL,
    row_version        BIGINT                  NOT NULL DEFAULT 0,
    CONSTRAINT pk_merchant_relationship PRIMARY KEY (id),
    CONSTRAINT ck_merchant_relationship_parent_merchant_id CHECK (parent_merchant_id <> child_merchant_id),
    CONSTRAINT ck_merchant_relationship_relation_type CHECK (relation_type = 'MANAGEMENT'),
    CONSTRAINT ck_merchant_relationship_state CHECK (state IN ('INIT', 'ACTIVE', 'REVOKED')),
    CONSTRAINT ck_merchant_relationship_row_version CHECK (row_version >= 0),
    CONSTRAINT ck_merchant_relationship_valid_to CHECK (valid_to IS NULL OR valid_to > valid_from)
);

CREATE TABLE merchant_action_grant
(
    id                VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at        TIMESTAMP(6)             NOT NULL,
    updated_at        TIMESTAMP(6)             NOT NULL,
    principal_type    VARCHAR(24) COLLATE "C"  NOT NULL,
    principal_id      VARCHAR(128) COLLATE "C" NOT NULL,
    payee_merchant_id VARCHAR(64) COLLATE "C"  NOT NULL,
    relationship_id   VARCHAR(64) COLLATE "C"  NULL,
    action            VARCHAR(32) COLLATE "C"  NOT NULL,
    state             VARCHAR(32) COLLATE "C"  NOT NULL,
    valid_from        TIMESTAMP(6)             NOT NULL,
    valid_to          TIMESTAMP(6)             NULL,
    row_version       BIGINT                   NOT NULL DEFAULT 0,
    CONSTRAINT pk_merchant_action_grant PRIMARY KEY (id),
    CONSTRAINT ck_merchant_action_grant_state CHECK (state IN ('INIT', 'ACTIVE', 'REVOKED')),
    CONSTRAINT ck_merchant_action_grant_principal_type CHECK (principal_type IN ('MERCHANT_APP', 'MERCHANT')),
    CONSTRAINT ck_merchant_action_grant_action CHECK (action IN ('CREATE_ORDER', 'REFUND', 'QUERY', 'MANAGE_BINDING')),
    CONSTRAINT ck_merchant_action_grant_row_version CHECK (row_version >= 0),
    CONSTRAINT ck_merchant_action_grant_valid_to CHECK (valid_to IS NULL OR valid_to > valid_from)
);

-- INIT and ACTIVE relationships/grants occupy the original generated active slot.
CREATE UNIQUE INDEX uk_merchant_relationship_active_pair ON merchant_relationship
    (parent_merchant_id, child_merchant_id, relation_type) WHERE state IN ('INIT', 'ACTIVE');
CREATE INDEX ix_merchant_relationship_child ON merchant_relationship (child_merchant_id, state);
CREATE UNIQUE INDEX uk_merchant_action_grant_active_scope ON merchant_action_grant
    (principal_type, principal_id, payee_merchant_id, action) WHERE state IN ('INIT', 'ACTIVE');
CREATE INDEX ix_merchant_action_grant_payee ON merchant_action_grant (payee_merchant_id, state);
