-- PostgreSQL initial schema; all historical changes are folded into the table definitions.

CREATE TABLE limit_policy_head
(
    id                VARCHAR(64) COLLATE "C" NOT NULL,
    created_at        TIMESTAMP(6)            NOT NULL,
    updated_at        TIMESTAMP(6)            NOT NULL,
    policy_id         VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id VARCHAR(64) COLLATE "C" NOT NULL,
    latest_version    INT                     NOT NULL DEFAULT 0,
    row_version       BIGINT                  NOT NULL DEFAULT 0,
    CONSTRAINT pk_limit_policy_head PRIMARY KEY (id),
    CONSTRAINT ck_limit_policy_head_latest_version CHECK (latest_version >= 0 AND row_version >= 0)
);

CREATE UNIQUE INDEX uk_limit_policy_head_policy_id ON limit_policy_head (policy_id);

CREATE TABLE limit_policy_revision
(
    id                VARCHAR(64) COLLATE "C" NOT NULL,
    created_at        TIMESTAMP(6)            NOT NULL,
    updated_at        TIMESTAMP(6)            NOT NULL,
    policy_id         VARCHAR(64) COLLATE "C" NOT NULL,
    policy_version    INT                     NOT NULL,
    policy_hash       VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id VARCHAR(64) COLLATE "C" NOT NULL,
    compiled_rules    TEXT                    NOT NULL,
    activated_at      TIMESTAMP(6)            NOT NULL,
    CONSTRAINT pk_limit_policy_revision PRIMARY KEY (id),
    CONSTRAINT ck_limit_policy_revision_policy_version CHECK (policy_version > 0)
);

CREATE UNIQUE INDEX uk_limit_policy_revision_version ON limit_policy_revision (policy_id, policy_version);

CREATE TABLE limit_rule_runtime
(
    id                  VARCHAR(64) COLLATE "C" NOT NULL,
    created_at          TIMESTAMP(6)            NOT NULL,
    updated_at          TIMESTAMP(6)            NOT NULL,
    owner_policy_id     VARCHAR(64) COLLATE "C" NOT NULL,
    policy_version      INT                     NOT NULL,
    rule_scope_id       VARCHAR(64) COLLATE "C" NOT NULL,
    merchant_id         VARCHAR(64) COLLATE "C" NOT NULL,
    metric              VARCHAR(24) COLLATE "C" NOT NULL,
    currency            VARCHAR(3) COLLATE "C"  NOT NULL,
    window_type         VARCHAR(16) COLLATE "C" NOT NULL,
    week_start          SMALLINT                NOT NULL DEFAULT 1,
    timezone            VARCHAR(64) COLLATE "C" NOT NULL,
    current_limit       BIGINT                  NOT NULL,
    enforcement_enabled BOOLEAN                 NOT NULL DEFAULT TRUE,
    metering_enabled    BOOLEAN                 NOT NULL DEFAULT TRUE,
    row_version         BIGINT                  NOT NULL DEFAULT 0
        CONSTRAINT ck_limit_rule_runtime_row_version CHECK (row_version >= 0),
    CONSTRAINT pk_limit_rule_runtime PRIMARY KEY (id),
    CONSTRAINT ck_limit_rule_runtime_current_limit
        CHECK (current_limit >= 0 AND week_start BETWEEN 1 AND 7 AND metering_enabled AND policy_version > 0),
    CONSTRAINT ck_limit_rule_runtime_currency CHECK (currency = 'CNY' AND CHAR_LENGTH(timezone) > 0)
);

CREATE UNIQUE INDEX uk_limit_rule_runtime_scope
    ON limit_rule_runtime (rule_scope_id, merchant_id, metric, currency, window_type);

CREATE TABLE limit_bucket
(
    id            VARCHAR(64) COLLATE "C" NOT NULL,
    created_at    TIMESTAMP(6)            NOT NULL,
    updated_at    TIMESTAMP(6)            NOT NULL,
    rule_scope_id VARCHAR(64) COLLATE "C" NOT NULL,
    merchant_id   VARCHAR(64) COLLATE "C" NOT NULL,
    metric        VARCHAR(24) COLLATE "C" NOT NULL,
    currency      VARCHAR(3) COLLATE "C"  NOT NULL,
    window_type   VARCHAR(16) COLLATE "C" NOT NULL,
    window_start  TIMESTAMP(6)            NOT NULL,
    window_end    TIMESTAMP(6)            NOT NULL,
    used_value    BIGINT                  NOT NULL DEFAULT 0,
    held_value    BIGINT                  NOT NULL DEFAULT 0,
    row_version   BIGINT                  NOT NULL DEFAULT 0
        CONSTRAINT ck_limit_bucket_row_version CHECK (row_version >= 0),
    CONSTRAINT pk_limit_bucket PRIMARY KEY (id),
    CONSTRAINT ck_limit_bucket_used_value CHECK (used_value >= 0 AND held_value >= 0),
    CONSTRAINT ck_limit_bucket_window_start CHECK (window_start < window_end)
);

CREATE UNIQUE INDEX uk_limit_bucket_scope_window ON limit_bucket (rule_scope_id, merchant_id, metric, currency,
                                                     window_type, window_start,
                                                     window_end);

CREATE INDEX ix_limit_bucket_merchant ON limit_bucket (merchant_id, window_type, window_start);

CREATE TABLE limit_operation_gate
(
    id                        VARCHAR(64) COLLATE "C" NOT NULL,
    created_at                TIMESTAMP(6)            NOT NULL,
    updated_at                TIMESTAMP(6)            NOT NULL,
    operation_id              VARCHAR(64) COLLATE "C" NOT NULL,
    payment_id                VARCHAR(64) COLLATE "C" NOT NULL,
    state                     VARCHAR(32) COLLATE "C" NOT NULL,
    payment_source_version    BIGINT                  NOT NULL DEFAULT 0,
    no_collection_evidence_id VARCHAR(64) COLLATE "C" NULL,
    row_version               BIGINT                  NOT NULL DEFAULT 0
        CONSTRAINT ck_limit_operation_gate_row_version CHECK (row_version >= 0),
    CONSTRAINT pk_limit_operation_gate PRIMARY KEY (id),
    CONSTRAINT ck_limit_operation_gate_payment_source_version CHECK (payment_source_version >= 0),
    CONSTRAINT ck_limit_operation_gate_state CHECK (state IN ('INIT', 'OPEN', 'FENCED'))
);

CREATE UNIQUE INDEX uk_limit_operation_gate_operation_id ON limit_operation_gate (operation_id);

CREATE UNIQUE INDEX uk_limit_operation_gate_payment ON limit_operation_gate (payment_id);

CREATE TABLE limit_reservation
(
    id                     VARCHAR(64) COLLATE "C" NOT NULL,
    created_at             TIMESTAMP(6)            NOT NULL,
    updated_at             TIMESTAMP(6)            NOT NULL,
    operation_id           VARCHAR(64) COLLATE "C" NOT NULL,
    payment_id             VARCHAR(64) COLLATE "C" NOT NULL,
    order_id               VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id      VARCHAR(64) COLLATE "C" NOT NULL,
    amount_minor           BIGINT                  NOT NULL,
    currency               VARCHAR(3) COLLATE "C"  NOT NULL,
    policy_id              VARCHAR(64) COLLATE "C" NOT NULL,
    policy_version         INT                     NOT NULL,
    policy_hash            VARCHAR(64) COLLATE "C" NOT NULL,
    request_digest         VARCHAR(64) COLLATE "C" NOT NULL,
    caller_service_id      VARCHAR(64) COLLATE "C" NOT NULL,
    initiated_at           TIMESTAMP(6)            NOT NULL,
    state                  VARCHAR(32) COLLATE "C" NOT NULL,
    reserve_expires_at     TIMESTAMP(6)            NOT NULL,
    expiry_lease_until     TIMESTAMP(6)            NULL,
    execution_epoch        BIGINT                  NOT NULL DEFAULT 0,
    active_attempt_id      VARCHAR(64) COLLATE "C" NULL,
    payment_source_version BIGINT                  NOT NULL DEFAULT 0,
    row_version            BIGINT                  NOT NULL DEFAULT 0,
    CONSTRAINT pk_limit_reservation PRIMARY KEY (id),
    CONSTRAINT ck_limit_reservation_amount_minor
        CHECK (amount_minor > 0 AND currency = 'CNY' AND policy_version > 0 AND reserve_expires_at > initiated_at),
    CONSTRAINT ck_limit_reservation_execution_epoch
        CHECK (execution_epoch >= 0 AND payment_source_version >= 0 AND row_version >= 0),
    CONSTRAINT ck_limit_reservation_state
        CHECK (state IN ('INIT', 'RESERVED', 'EXECUTING', 'CONFIRMED', 'RELEASED', 'EXPIRED'))
);

CREATE UNIQUE INDEX uk_limit_reservation_operation ON limit_reservation (operation_id);

CREATE UNIQUE INDEX uk_limit_reservation_payment ON limit_reservation (payment_id);

CREATE INDEX ix_limit_reservation_expire ON limit_reservation (state, reserve_expires_at, id);

CREATE TABLE limit_reservation_item
(
    id             VARCHAR(64) COLLATE "C" NOT NULL,
    created_at     TIMESTAMP(6)            NOT NULL,
    updated_at     TIMESTAMP(6)            NOT NULL,
    reservation_id VARCHAR(64) COLLATE "C" NOT NULL,
    bucket_id      VARCHAR(64) COLLATE "C" NOT NULL,
    reserved_value BIGINT                  NOT NULL,
    consumed_value BIGINT                  NOT NULL DEFAULT 0,
    restored_value BIGINT                  NOT NULL DEFAULT 0,
    CONSTRAINT pk_limit_reservation_item PRIMARY KEY (id),
    CONSTRAINT ck_limit_reservation_item_reserved_value CHECK (reserved_value > 0 AND consumed_value >= 0 AND restored_value >= 0),
    CONSTRAINT ck_limit_reservation_item_consumed_value
        CHECK (consumed_value <= reserved_value AND restored_value <= consumed_value)
);

CREATE UNIQUE INDEX uk_limit_reservation_item_bucket ON limit_reservation_item (reservation_id, bucket_id);

CREATE TABLE limit_execution_grant
(
    id              VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at      TIMESTAMP(6)             NOT NULL,
    updated_at      TIMESTAMP(6)             NOT NULL,
    operation_id    VARCHAR(64) COLLATE "C"  NOT NULL,
    payment_id      VARCHAR(64) COLLATE "C"  NOT NULL,
    attempt_id      VARCHAR(64) COLLATE "C"  NOT NULL,
    execution_epoch BIGINT                   NOT NULL,
    request_key     VARCHAR(128) COLLATE "C" NOT NULL,
    permit_key_id   VARCHAR(64) COLLATE "C"  NOT NULL,
    permit_hash     VARCHAR(64) COLLATE "C"  NOT NULL,
    CONSTRAINT pk_limit_execution_grant PRIMARY KEY (id),
    CONSTRAINT ck_limit_execution_grant_execution_epoch CHECK (execution_epoch > 0)
);

CREATE UNIQUE INDEX uk_limit_execution_grant_epoch ON limit_execution_grant (operation_id, execution_epoch);

CREATE UNIQUE INDEX uk_limit_execution_grant_request ON limit_execution_grant (operation_id, request_key);

CREATE TABLE limit_settlement_receipt
(
    id                VARCHAR(64) COLLATE "C" NOT NULL,
    created_at        TIMESTAMP(6)            NOT NULL,
    updated_at        TIMESTAMP(6)            NOT NULL,
    operation_id      VARCHAR(64) COLLATE "C" NOT NULL,
    payment_id        VARCHAR(64) COLLATE "C" NOT NULL,
    kind              VARCHAR(32) COLLATE "C" NOT NULL,
    business_event_id VARCHAR(64) COLLATE "C" NOT NULL,
    request_digest    VARCHAR(64) COLLATE "C" NOT NULL,
    payment_version   BIGINT                  NOT NULL,
    evidence_id       VARCHAR(64) COLLATE "C" NOT NULL,
    CONSTRAINT pk_limit_settlement_receipt PRIMARY KEY (id),
    CONSTRAINT ck_limit_settlement_receipt_kind CHECK (kind IN ('CONFIRM', 'RELEASE') AND payment_version > 0)
);

CREATE UNIQUE INDEX uk_limit_settlement_receipt_operation ON limit_settlement_receipt (operation_id);

CREATE UNIQUE INDEX uk_limit_settlement_receipt_event ON limit_settlement_receipt (business_event_id);

CREATE TABLE limit_refund_receipt
(
    id                                VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_limit_refund_receipt PRIMARY KEY,
    created_at                        TIMESTAMP(6)            NOT NULL,
    updated_at                        TIMESTAMP(6)            NOT NULL,
    caller_service_id                 VARCHAR(64) COLLATE "C" NOT NULL,
    operation_id                      VARCHAR(64) COLLATE "C" NOT NULL,
    payment_id                        VARCHAR(64) COLLATE "C" NOT NULL,
    refund_id                         VARCHAR(64) COLLATE "C" NOT NULL,
    refund_version                    BIGINT                  NOT NULL,
    business_event_id                 VARCHAR(64) COLLATE "C" NOT NULL,
    refund_evidence_id                VARCHAR(64) COLLATE "C" NOT NULL,
    request_digest                    VARCHAR(64) COLLATE "C" NOT NULL,
    cumulative_payment_refunded_minor BIGINT                  NOT NULL,
    verified_payment_refunded_minor   BIGINT                  NOT NULL,
    verified_payment_refund_version   BIGINT                  NOT NULL,
    result                            VARCHAR(32) COLLATE "C" NOT NULL,
    restored_amount_minor             BIGINT                  NOT NULL,
    restored_payment_count            BOOLEAN                 NOT NULL,
    accepted_at                       TIMESTAMP(6)            NOT NULL,
    CONSTRAINT ck_limit_refund_receipt_refund_version CHECK (
        refund_version > 0
            AND cumulative_payment_refunded_minor > 0
            AND verified_payment_refunded_minor >= cumulative_payment_refunded_minor
            AND verified_payment_refund_version > 0
            AND restored_amount_minor >= 0
            AND restored_amount_minor <= verified_payment_refunded_minor
            AND (
            (restored_amount_minor > 0 OR restored_payment_count) AND result = 'RESTORED'
                OR restored_amount_minor = 0 AND NOT restored_payment_count AND result = 'NO_ACTION'
            )
        )
);

CREATE UNIQUE INDEX uk_limit_refund_receipt_refund ON limit_refund_receipt (refund_id);

CREATE INDEX ix_limit_refund_receipt_operation ON limit_refund_receipt (operation_id);
