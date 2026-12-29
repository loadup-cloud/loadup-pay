-- PostgreSQL initial schema.

CREATE TABLE merchant_profile
(
    id              VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_merchant_profile PRIMARY KEY,

    merchant_code   VARCHAR(64) COLLATE "C"  NOT NULL,
    name            VARCHAR(200) COLLATE "C" NOT NULL,
    logo_url        VARCHAR(512) COLLATE "C",
    short_name      VARCHAR(100) COLLATE "C",
    type            VARCHAR(32) COLLATE "C"  NOT NULL,
    industry        VARCHAR(64) COLLATE "C"  NOT NULL,
    country         VARCHAR(2) COLLATE "C"   NOT NULL,
    province        VARCHAR(64) COLLATE "C",
    city            VARCHAR(64) COLLATE "C",
    address         VARCHAR(500) COLLATE "C",
    registration_no VARCHAR(64) COLLATE "C",
    contact_name    VARCHAR(100) COLLATE "C",
    contact_phone   VARCHAR(32) COLLATE "C",
    contact_email   VARCHAR(200) COLLATE "C",
    status          VARCHAR(32) COLLATE "C"  NOT NULL,
    row_version     BIGINT                   NOT NULL
        CONSTRAINT ck_merchant_profile_row_version CHECK (row_version >= 0),
    created_by      VARCHAR(256) COLLATE "C" NOT NULL,
    updated_by      VARCHAR(256) COLLATE "C" NOT NULL,
    created_at      TIMESTAMP(6)             NOT NULL,
    updated_at      TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_merchant_profile_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
);

CREATE UNIQUE INDEX uk_merchant_profile_code ON merchant_profile (merchant_code);

CREATE INDEX ix_merchant_profile_page ON merchant_profile (status, created_at);
