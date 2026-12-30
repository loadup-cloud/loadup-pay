-- PostgreSQL initial schema; all historical changes are folded into the table definitions.

CREATE TABLE realtime_trade_order_projection
(
    id                  VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_realtime_trade_order_projection PRIMARY KEY,
    created_at          TIMESTAMP(6)            NOT NULL,
    updated_at          TIMESTAMP(6)            NOT NULL,
    order_id            VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id   VARCHAR(64) COLLATE "C" NOT NULL,
    store_id VARCHAR(64) COLLATE "C",
    store_code VARCHAR(64) COLLATE "C",
    store_name VARCHAR(128) COLLATE "C",
    merchant_code VARCHAR(64) COLLATE "C",
    merchant_name VARCHAR(200) COLLATE "C",
    routing_profile_ref VARCHAR(128) COLLATE "C",
    merchant_order_no   VARCHAR(64) COLLATE "C" NOT NULL,
    state               VARCHAR(32) COLLATE "C" NOT NULL,
    business_created_at TIMESTAMP(6)            NOT NULL,
    source_version      BIGINT                  NOT NULL,
    content_hash        VARCHAR(64) COLLATE "C" NOT NULL,
    payload             TEXT                    NOT NULL,
    snapshot_at         TIMESTAMP(6)            NOT NULL,
    CONSTRAINT ck_realtime_trade_order_projection_source_version CHECK (source_version >= 0),
    CONSTRAINT ck_realtime_trade_order_projection_payload CHECK (payload:: json IS NOT NULL AND OCTET_LENGTH(payload) <= 1048576),
    CONSTRAINT ck_realtime_trade_order_projection_state CHECK (state IN ('INIT', 'PENDING', 'CLOSING', 'PAID', 'CLOSED'))
);

CREATE INDEX ix_realtime_trade_order_projection_store
    ON realtime_trade_order_projection (payee_merchant_id, store_id, business_created_at);

CREATE UNIQUE INDEX uk_realtime_trade_order_projection_order_id ON realtime_trade_order_projection (order_id);

CREATE INDEX ix_realtime_trade_order_projection_page
    ON realtime_trade_order_projection (payee_merchant_id, business_created_at, order_id);

CREATE UNIQUE INDEX uk_realtime_trade_order_projection_merchant_order
    ON realtime_trade_order_projection (payee_merchant_id, merchant_order_no);

CREATE TABLE realtime_trade_payment_projection
(
    id                  VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_realtime_trade_payment_projection PRIMARY KEY,
    created_at          TIMESTAMP(6)            NOT NULL,
    updated_at          TIMESTAMP(6)            NOT NULL,
    payment_id          VARCHAR(64) COLLATE "C" NOT NULL,
    order_id            VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id   VARCHAR(64) COLLATE "C" NOT NULL,
    store_id VARCHAR(64) COLLATE "C",
    store_code VARCHAR(64) COLLATE "C",
    store_name VARCHAR(128) COLLATE "C",
    merchant_code VARCHAR(64) COLLATE "C",
    merchant_name VARCHAR(200) COLLATE "C",
    routing_profile_ref VARCHAR(128) COLLATE "C",
    binding_revision_id VARCHAR(64) COLLATE "C",
    state               VARCHAR(32) COLLATE "C" NOT NULL,
    business_created_at TIMESTAMP(6)            NOT NULL,
    source_version      BIGINT                  NOT NULL,
    content_hash        VARCHAR(64) COLLATE "C" NOT NULL,
    payload             TEXT                    NOT NULL,
    snapshot_at         TIMESTAMP(6)            NOT NULL,
    CONSTRAINT ck_realtime_trade_payment_projection_source_version CHECK (source_version >= 0),
    CONSTRAINT ck_realtime_trade_payment_projection_payload CHECK (payload:: json IS NOT NULL AND OCTET_LENGTH(payload) <= 1048576),
    CONSTRAINT ck_realtime_trade_payment_projection_state
        CHECK (state IN ('INIT', 'PROCESSING', 'UNKNOWN', 'CLOSING', 'SUCCEEDED', 'FAILED', 'CLOSED'))
);

CREATE INDEX ix_realtime_trade_payment_projection_store
    ON realtime_trade_payment_projection (payee_merchant_id, store_id, business_created_at);

CREATE UNIQUE INDEX uk_realtime_trade_payment_projection_payment_id ON realtime_trade_payment_projection (payment_id);

CREATE INDEX ix_realtime_trade_payment_projection_page
    ON realtime_trade_payment_projection (payee_merchant_id, business_created_at, payment_id);

CREATE INDEX ix_realtime_trade_payment_projection_order
    ON realtime_trade_payment_projection (payee_merchant_id, order_id, payment_id);

CREATE TABLE realtime_trade_refund_projection
(
    id                  VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_realtime_trade_refund_projection PRIMARY KEY,
    created_at          TIMESTAMP(6)            NOT NULL,
    updated_at          TIMESTAMP(6)            NOT NULL,
    refund_id           VARCHAR(64) COLLATE "C" NOT NULL,
    refund_request_id   VARCHAR(64) COLLATE "C" NOT NULL,
    payment_id          VARCHAR(64) COLLATE "C" NOT NULL,
    order_id            VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id   VARCHAR(64) COLLATE "C" NOT NULL,
    store_id VARCHAR(64) COLLATE "C",
    store_code VARCHAR(64) COLLATE "C",
    store_name VARCHAR(128) COLLATE "C",
    merchant_code VARCHAR(64) COLLATE "C",
    merchant_name VARCHAR(200) COLLATE "C",
    routing_profile_ref VARCHAR(128) COLLATE "C",
    state               VARCHAR(32) COLLATE "C" NOT NULL,
    business_created_at TIMESTAMP(6)            NOT NULL,
    source_version      BIGINT                  NOT NULL,
    content_hash        VARCHAR(64) COLLATE "C" NOT NULL,
    payload             TEXT                    NOT NULL,
    snapshot_at         TIMESTAMP(6)            NOT NULL,
    CONSTRAINT ck_realtime_trade_refund_projection_source_version CHECK (source_version >= 0),
    CONSTRAINT ck_realtime_trade_refund_projection_payload CHECK (payload:: json IS NOT NULL AND OCTET_LENGTH(payload) <= 1048576),
    CONSTRAINT ck_realtime_trade_refund_projection_state CHECK (state IN ('INIT', 'PROCESSING', 'UNKNOWN', 'SUCCEEDED', 'FAILED'))
);

CREATE INDEX ix_realtime_trade_refund_projection_store
    ON realtime_trade_refund_projection (payee_merchant_id, store_id, business_created_at);

CREATE UNIQUE INDEX uk_realtime_trade_refund_projection_refund_id ON realtime_trade_refund_projection (refund_id);

CREATE INDEX ix_realtime_trade_refund_projection_page
    ON realtime_trade_refund_projection (payee_merchant_id, business_created_at, refund_id);

CREATE INDEX ix_realtime_trade_refund_projection_order
    ON realtime_trade_refund_projection (payee_merchant_id, order_id, refund_id);

CREATE INDEX ix_realtime_trade_refund_projection_request
    ON realtime_trade_refund_projection (payee_merchant_id, refund_request_id, refund_id);

CREATE TABLE realtime_trade_refund_request_projection
(
    id                  VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_realtime_trade_refund_request_projection PRIMARY KEY,
    created_at          TIMESTAMP(6)            NOT NULL,
    updated_at          TIMESTAMP(6)            NOT NULL,
    refund_request_id   VARCHAR(64) COLLATE "C" NOT NULL,
    order_id            VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id   VARCHAR(64) COLLATE "C" NOT NULL,
    store_id VARCHAR(64) COLLATE "C",
    store_code VARCHAR(64) COLLATE "C",
    store_name VARCHAR(128) COLLATE "C",
    merchant_code VARCHAR(64) COLLATE "C",
    merchant_name VARCHAR(200) COLLATE "C",
    routing_profile_ref VARCHAR(128) COLLATE "C",
    merchant_refund_no  VARCHAR(64) COLLATE "C" NOT NULL,
    state               VARCHAR(32) COLLATE "C" NOT NULL,
    business_created_at TIMESTAMP(6)            NOT NULL,
    source_version      BIGINT                  NOT NULL,
    content_hash        VARCHAR(64) COLLATE "C" NOT NULL,
    payload             TEXT                    NOT NULL,
    snapshot_at         TIMESTAMP(6)            NOT NULL,
    CONSTRAINT ck_realtime_trade_refund_request_projection_source_version CHECK (source_version >= 0),
    CONSTRAINT ck_realtime_trade_refund_request_projection_payload CHECK (payload:: json IS NOT NULL AND OCTET_LENGTH(payload) <= 1048576),
    CONSTRAINT ck_realtime_trade_refund_request_projection_state
        CHECK (state IN ('INIT', 'PROCESSING', 'SUCCEEDED', 'PARTIAL_SUCCEEDED', 'FAILED'))
);

CREATE INDEX ix_realtime_trade_refund_request_projection_store
    ON realtime_trade_refund_request_projection (payee_merchant_id, store_id, business_created_at);

CREATE UNIQUE INDEX uk_realtime_trade_refund_request_projection_refund_request_id
    ON realtime_trade_refund_request_projection (refund_request_id);

CREATE UNIQUE INDEX uk_realtime_trade_refund_request_projection_merchant_refund_no
    ON realtime_trade_refund_request_projection (payee_merchant_id, merchant_refund_no);

CREATE TABLE realtime_trade_refund_summary
(
    id                VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_realtime_trade_refund_summary PRIMARY KEY,
    created_at        TIMESTAMP(6)            NOT NULL,
    updated_at        TIMESTAMP(6)            NOT NULL,
    order_id          VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id VARCHAR(64) COLLATE "C" NOT NULL,
    store_id VARCHAR(64) COLLATE "C",
    store_code VARCHAR(64) COLLATE "C",
    store_name VARCHAR(128) COLLATE "C",
    merchant_code VARCHAR(64) COLLATE "C",
    merchant_name VARCHAR(200) COLLATE "C",
    routing_profile_ref VARCHAR(128) COLLATE "C",
    source_version    BIGINT                  NOT NULL,
    content_hash      VARCHAR(64) COLLATE "C" NOT NULL,
    payload           TEXT                    NOT NULL,
    snapshot_at       TIMESTAMP(6)            NOT NULL,
    CONSTRAINT ck_realtime_trade_refund_summary_source_version CHECK (source_version >= 0),
    CONSTRAINT ck_realtime_trade_refund_summary_payload CHECK (payload:: json IS NOT NULL AND OCTET_LENGTH(payload) <= 1048576)
);

CREATE INDEX ix_realtime_trade_refund_summary_store
    ON realtime_trade_refund_summary (payee_merchant_id, store_id, created_at);

CREATE UNIQUE INDEX uk_realtime_trade_refund_summary_order_id ON realtime_trade_refund_summary (order_id);

CREATE TABLE realtime_trade_projection_receipt
(
    id                VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_realtime_trade_projection_receipt PRIMARY KEY,
    created_at        TIMESTAMP(6)            NOT NULL,
    updated_at        TIMESTAMP(6)            NOT NULL,
    delivery_id       VARCHAR(64) COLLATE "C" NOT NULL,
    business_event_id VARCHAR(64) COLLATE "C" NOT NULL,
    producer          VARCHAR(32) COLLATE "C" NOT NULL,
    aggregate_id      VARCHAR(64) COLLATE "C" NOT NULL,
    source_version    BIGINT                  NOT NULL,
    projected_version BIGINT                  NOT NULL,
    disposition       VARCHAR(24) COLLATE "C" NOT NULL,
    request_digest    VARCHAR(64) COLLATE "C" NOT NULL,
    caller_service_id VARCHAR(64) COLLATE "C" NOT NULL,
    accepted_at       TIMESTAMP(6)            NOT NULL,
    CONSTRAINT ck_realtime_trade_projection_receipt_source_version CHECK (source_version >= 0 AND projected_version >= source_version),
    CONSTRAINT ck_realtime_trade_projection_receipt_disposition CHECK (disposition IN ('APPLIED', 'DUPLICATE', 'STALE'))
);

CREATE UNIQUE INDEX uk_realtime_trade_projection_receipt_delivery ON realtime_trade_projection_receipt (producer, delivery_id);

CREATE INDEX ix_realtime_trade_projection_receipt_source
    ON realtime_trade_projection_receipt (producer, aggregate_id, source_version);
