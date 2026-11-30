-- Customer-owned tables. Framework components own merchant_profile, global_unique and sequence allocation.
-- Tenant identity selects the PostgreSQL schema; business tables do not carry a tenant column.

CREATE TABLE merchant_relationship
(
    uk_merchant_relationship_slot SMALLINT GENERATED ALWAYS AS (CASE WHEN state IN ('INIT', 'ACTIVE') THEN 1 END) STORED,
    id                 VARCHAR(64) NOT NULL,
    created_at         DATETIME(6) NOT NULL,
    updated_at         DATETIME(6) NOT NULL,
    deleted            BOOLEAN                 NOT NULL DEFAULT FALSE,
    parent_merchant_id VARCHAR(64) NOT NULL,
    child_merchant_id  VARCHAR(64) NOT NULL,
    relation_type      VARCHAR(24) NOT NULL,
    state              VARCHAR(24) NOT NULL,
    valid_from         DATETIME(6) NOT NULL,
    valid_to           DATETIME(6) NULL,
    row_version        BIGINT                  NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CHECK (parent_merchant_id <> child_merchant_id),
    CHECK (relation_type = 'MANAGEMENT'),
    CHECK (state IN ('INIT', 'ACTIVE', 'REVOKED')),
    CHECK (row_version >= 0),
    CHECK (valid_to IS NULL OR valid_to > valid_from)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

CREATE TABLE merchant_action_grant
(
    uk_merchant_action_slot SMALLINT GENERATED ALWAYS AS (CASE WHEN state IN ('INIT', 'ACTIVE') THEN 1 END) STORED,
    id                VARCHAR(64)  NOT NULL,
    created_at        DATETIME(6) NOT NULL,
    updated_at        DATETIME(6) NOT NULL,
    deleted           BOOLEAN                  NOT NULL DEFAULT FALSE,
    principal_type    VARCHAR(24)  NOT NULL,
    principal_id      VARCHAR(128) NOT NULL,
    payee_merchant_id VARCHAR(64)  NOT NULL,
    relationship_id   VARCHAR(64)  NULL,
    action            VARCHAR(32)  NOT NULL,
    state             VARCHAR(24)  NOT NULL,
    valid_from        DATETIME(6) NOT NULL,
    valid_to          DATETIME(6) NULL,
    row_version       BIGINT                   NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CHECK (state IN ('INIT', 'ACTIVE', 'REVOKED')),
    CHECK (principal_type IN ('MERCHANT_APP', 'MERCHANT', 'OPERATOR')),
    CHECK (action IN ('CREATE_ORDER', 'REFUND', 'QUERY', 'MANAGE_BINDING')),
    CHECK (row_version >= 0),
    CHECK (valid_to IS NULL OR valid_to > valid_from)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

-- INIT and ACTIVE relationships/grants occupy the original generated active slot.
CREATE UNIQUE INDEX uk_merchant_relationship ON merchant_relationship (parent_merchant_id, child_merchant_id, relation_type, uk_merchant_relationship_slot);
CREATE INDEX ix_relationship_child ON merchant_relationship (child_merchant_id, state);
CREATE UNIQUE INDEX uk_merchant_action ON merchant_action_grant (principal_type, principal_id, payee_merchant_id, action, uk_merchant_action_slot);
CREATE INDEX ix_grant_payee ON merchant_action_grant (payee_merchant_id, state);
