CREATE TABLE merchant_contract
(
    id              VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_merchant_contract PRIMARY KEY,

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
    CONSTRAINT ck_merchant_contract_generation CHECK (generation > 0 AND active_revision > 0),
    CONSTRAINT ck_merchant_contract_status CHECK (status IN ('NORMAL', 'SUSPENDED', 'TERMINATED'))
);

CREATE UNIQUE INDEX uk_merchant_contract_product ON merchant_contract (merchant_id, product_id);

CREATE UNIQUE INDEX uk_merchant_contract_request ON merchant_contract (request_key);

CREATE INDEX ix_merchant_contract_page ON merchant_contract (merchant_id, created_at);

CREATE TABLE merchant_contract_revision
(
    id            VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_merchant_contract_revision PRIMARY KEY,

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
    CONSTRAINT ck_merchant_contract_revision_number CHECK (revision > 0)
);

CREATE UNIQUE INDEX uk_merchant_contract_revision_number ON merchant_contract_revision (contract_id, revision);

CREATE UNIQUE INDEX uk_merchant_contract_revision_request
    ON merchant_contract_revision (contract_id, request_key);

CREATE TABLE merchant_contract_activation
(
    id VARCHAR(64) COLLATE "C" NOT NULL CONSTRAINT pk_merchant_contract_activation PRIMARY KEY,
    contract_id VARCHAR(64) COLLATE "C" NOT NULL,
    generation BIGINT NOT NULL,
    previous_revision INT NOT NULL,
    active_revision INT NOT NULL,
    request_key VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest VARCHAR(64) COLLATE "C" NOT NULL,
    activated_by VARCHAR(128) COLLATE "C" NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT ck_merchant_contract_activation_revision CHECK
        (generation > 1 AND previous_revision > 0 AND active_revision > previous_revision)
);
CREATE UNIQUE INDEX uk_merchant_contract_activation_generation ON merchant_contract_activation (contract_id, generation);
CREATE UNIQUE INDEX uk_merchant_contract_activation_request ON merchant_contract_activation (contract_id, request_key);
