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
    CONSTRAINT ck_product_contract_catalog_version_kind CHECK
        (kind IN ('CONDITION', 'CONDITION_GROUP', 'PRODUCT', 'SALES_PLAN', 'PREDICATE')),
    CONSTRAINT ck_product_contract_catalog_version_product CHECK ((kind = 'PRODUCT') = (product_id IS NOT NULL)),
    CONSTRAINT ck_product_contract_catalog_version_number CHECK (version > 0),
    CONSTRAINT ck_product_contract_catalog_version_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED'))
);

CREATE UNIQUE INDEX uk_product_contract_catalog_version_kind_code_version ON product_contract_catalog_version (kind, code, version);

CREATE UNIQUE INDEX uk_product_contract_catalog_version_product_version
    ON product_contract_catalog_version (product_id, version) WHERE kind = 'PRODUCT';

CREATE INDEX ix_product_contract_catalog_version_page
    ON product_contract_catalog_version (kind, status, updated_at);
