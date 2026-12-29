-- PostgreSQL initial schema.

CREATE TABLE product_contract_catalog_version
(
    id          VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_product_contract_catalog_version PRIMARY KEY,

    product_id  VARCHAR(64) COLLATE "C" NULL,
    kind        VARCHAR(32) COLLATE "C"  NOT NULL,
    code        VARCHAR(128) COLLATE "C" NOT NULL,
    version     INT                      NOT NULL,
    status      VARCHAR(32) COLLATE "C"  NOT NULL,
    row_version BIGINT                   NOT NULL
        CONSTRAINT ck_product_contract_catalog_version_row_version CHECK (row_version >= 0),
    content     TEXT                     NOT NULL,
    updated_by  VARCHAR(256) COLLATE "C" NOT NULL,
    created_at  TIMESTAMP(6)             NOT NULL,
    updated_at  TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_product_contract_catalog_version_product CHECK ((kind = 'PRODUCT') = (product_id IS NOT NULL)),
    CONSTRAINT ck_product_contract_catalog_version_number CHECK (version > 0),
    CONSTRAINT ck_product_contract_catalog_version_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED'))
);

CREATE UNIQUE INDEX uk_product_contract_catalog_version_kind_code_version ON product_contract_catalog_version (kind, code, version);

CREATE UNIQUE INDEX uk_product_contract_catalog_version_product_version
    ON product_contract_catalog_version (product_id, version) WHERE kind = 'PRODUCT';

CREATE INDEX ix_product_contract_catalog_version_page
    ON product_contract_catalog_version (kind, status, updated_at);

CREATE TABLE product_merchant_contract
(
    id              VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_product_merchant_contract PRIMARY KEY,

    merchant_id     VARCHAR(64) COLLATE "C"  NOT NULL,
    product_id       VARCHAR(64) COLLATE "C" NOT NULL,
    active_revision INT NOT NULL DEFAULT 1,
    plan_version_id VARCHAR(64) COLLATE "C"  NOT NULL,
    status          VARCHAR(32) COLLATE "C"  NOT NULL,
    generation      BIGINT                   NOT NULL,
    request_key     VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest  VARCHAR(64) COLLATE "C"  NOT NULL,
    created_by      VARCHAR(256) COLLATE "C" NOT NULL,
    created_at      TIMESTAMP(6)             NOT NULL,
    updated_at      TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_product_merchant_contract_generation CHECK (generation > 0 AND active_revision > 0),
    CONSTRAINT ck_product_merchant_contract_status CHECK (status IN ('NORMAL', 'SUSPENDED', 'TERMINATED'))
);

CREATE UNIQUE INDEX uk_product_merchant_contract_product ON product_merchant_contract (merchant_id, product_id);

CREATE UNIQUE INDEX uk_product_merchant_contract_request ON product_merchant_contract (request_key);

CREATE INDEX ix_product_merchant_contract_page ON product_merchant_contract (merchant_id, created_at);

CREATE TABLE product_merchant_contract_revision
(
    id            VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_product_merchant_contract_revision PRIMARY KEY,

    contract_id   VARCHAR(64) COLLATE "C"  NOT NULL,
    plan_version_id VARCHAR(64) COLLATE "C" NOT NULL,
    request_key   VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest VARCHAR(64) COLLATE "C" NOT NULL,
    signed_by     VARCHAR(128) COLLATE "C" NOT NULL,
    revision      INT                      NOT NULL,
    snapshot      TEXT                     NOT NULL,
    snapshot_hash VARCHAR(128) COLLATE "C" NOT NULL,
    created_at    TIMESTAMP(6)             NOT NULL,
    updated_at    TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_product_merchant_contract_revision_number CHECK (revision > 0)
);

CREATE UNIQUE INDEX uk_product_merchant_contract_revision_number ON product_merchant_contract_revision (contract_id, revision);

CREATE UNIQUE INDEX uk_product_merchant_contract_revision_request
    ON product_merchant_contract_revision (contract_id, request_key);

CREATE TABLE product_contract_activation
(
    id VARCHAR(64) COLLATE "C" NOT NULL CONSTRAINT pk_product_contract_activation PRIMARY KEY,
    contract_id VARCHAR(64) COLLATE "C" NOT NULL,
    generation BIGINT NOT NULL,
    previous_revision INT NOT NULL,
    active_revision INT NOT NULL,
    request_key VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest VARCHAR(64) COLLATE "C" NOT NULL,
    activated_by VARCHAR(128) COLLATE "C" NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT ck_product_contract_activation_revision CHECK
        (generation > 1 AND previous_revision > 0 AND active_revision > previous_revision)
);
CREATE UNIQUE INDEX uk_product_contract_activation_generation ON product_contract_activation (contract_id, generation);
CREATE UNIQUE INDEX uk_product_contract_activation_request ON product_contract_activation (contract_id, request_key);
