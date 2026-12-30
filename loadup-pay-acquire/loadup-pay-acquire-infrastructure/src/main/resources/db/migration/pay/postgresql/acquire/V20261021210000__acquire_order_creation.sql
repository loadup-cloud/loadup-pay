-- PostgreSQL initial schema; all historical changes are folded into the table definitions.

CREATE TABLE acquire_order_create_intent
(
    id                 VARCHAR(64) COLLATE "C" NOT NULL,
    created_at         TIMESTAMP(6)            NOT NULL,
    updated_at         TIMESTAMP(6)            NOT NULL,
    payee_merchant_id  VARCHAR(64) COLLATE "C" NOT NULL,
    merchant_order_no  VARCHAR(64) COLLATE "C" NOT NULL,
    order_id           VARCHAR(64) COLLATE "C" NOT NULL,
    request_digest     VARCHAR(64) COLLATE "C" NOT NULL,
    caller_scope_hash  VARCHAR(64) COLLATE "C" NOT NULL,
    entry_mode         VARCHAR(24) COLLATE "C" NOT NULL,
    intent_payload     TEXT                    NOT NULL,
    state              VARCHAR(32) COLLATE "C" NOT NULL,
    admission_id       VARCHAR(64) COLLATE "C" NULL,
    materialize_before TIMESTAMP(6)            NULL,
    result_code        VARCHAR(64) COLLATE "C" NULL,
    row_version        BIGINT                  NOT NULL DEFAULT 0,
    CONSTRAINT pk_acquire_order_create_intent PRIMARY KEY (id),
    CONSTRAINT ck_acquire_order_create_intent_row_version CHECK (row_version >= 0),
    CONSTRAINT ck_acquire_order_create_intent_state
        CHECK ((state = 'INIT' AND admission_id IS NULL AND materialize_before IS NULL AND result_code IS NULL)
        OR (state = 'REJECTED' AND admission_id IS NOT NULL AND result_code IS NOT NULL)
        OR (state IN ('COMPLETED', 'EXPIRED') AND admission_id IS NOT NULL AND materialize_before IS NOT NULL AND
            result_code IS NOT NULL)),
    initial_session_id VARCHAR(64) COLLATE "C" NULL,
    CONSTRAINT ck_acquire_order_create_intent_entry_state CHECK (
        entry_mode IN ('ORDER', 'CHECKOUT', 'DIRECT_PAY') AND state IN ('INIT', 'COMPLETED', 'REJECTED', 'EXPIRED')),
    CONSTRAINT ck_acquire_order_create_intent_initial_session CHECK (
        (entry_mode IN ('ORDER', 'DIRECT_PAY') AND initial_session_id IS NULL)
            OR (entry_mode = 'CHECKOUT' AND initial_session_id IS NOT NULL))
);

CREATE UNIQUE INDEX uk_acquire_order_create_intent_merchant
    ON acquire_order_create_intent (payee_merchant_id, merchant_order_no);

CREATE UNIQUE INDEX uk_acquire_order_create_intent_order ON acquire_order_create_intent (order_id);

CREATE INDEX ix_acquire_order_create_intent_recovery ON acquire_order_create_intent (state, updated_at);

CREATE UNIQUE INDEX uk_acquire_order_create_intent_initial_session ON acquire_order_create_intent (initial_session_id);

CREATE TABLE acquire_order
(
    id                       VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at               TIMESTAMP(6)             NOT NULL,
    updated_at               TIMESTAMP(6)             NOT NULL,
    payee_merchant_id        VARCHAR(64) COLLATE "C"  NOT NULL,
    store_id VARCHAR(64) COLLATE "C",
    store_code VARCHAR(64) COLLATE "C",
    store_name VARCHAR(128) COLLATE "C",
    merchant_code VARCHAR(64) COLLATE "C",
    merchant_name VARCHAR(200) COLLATE "C",
    routing_profile_ref VARCHAR(128) COLLATE "C",
    merchant_order_no        VARCHAR(64) COLLATE "C"  NOT NULL,
    admission_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    contract_snapshot_id     VARCHAR(64) COLLATE "C"  NOT NULL,
    subject                  VARCHAR(200) COLLATE "C" NOT NULL,
    currency                 VARCHAR(3) COLLATE "C"   NOT NULL,
    amount_minor             BIGINT                   NOT NULL,
    paid_amount_minor        BIGINT                   NOT NULL DEFAULT 0,
    payment_reserved_minor   BIGINT                   NOT NULL DEFAULT 0,
    successful_payment_count INT                      NOT NULL DEFAULT 0,
    reserved_payment_count   INT                      NOT NULL DEFAULT 0,
    state                    VARCHAR(32) COLLATE "C"  NOT NULL,
    admitted_at              TIMESTAMP(6)             NOT NULL,
    order_due_at             TIMESTAMP(6)             NOT NULL,
    deadline_version         BIGINT                   NOT NULL DEFAULT 1,
    close_epoch              BIGINT                   NOT NULL DEFAULT 0,
    paid_at                  TIMESTAMP(6)             NULL,
    closed_at                TIMESTAMP(6)             NULL,
    row_version              BIGINT                   NOT NULL DEFAULT 0,
    CONSTRAINT pk_acquire_order PRIMARY KEY (id),
    CONSTRAINT ck_acquire_order_amount_minor CHECK (amount_minor > 0 AND currency = 'CNY'),
    CONSTRAINT ck_acquire_order_row_version CHECK (row_version >= 0 AND deadline_version > 0 AND close_epoch >= 0),
    CONSTRAINT ck_acquire_order_paid_amount_minor CHECK (paid_amount_minor >= 0 AND payment_reserved_minor >= 0),
    CONSTRAINT ck_acquire_order_reserved_balance
        CHECK (paid_amount_minor <= amount_minor AND payment_reserved_minor <= amount_minor - paid_amount_minor),
    CONSTRAINT ck_acquire_order_successful_payment_count CHECK (successful_payment_count >= 0 AND reserved_payment_count >= 0),
    CONSTRAINT ck_acquire_order_state CHECK (state IN ('INIT', 'PENDING', 'CLOSING', 'PAID', 'CLOSED')),
    CONSTRAINT ck_acquire_order_paid_balance
        CHECK (state <> 'PAID' OR (paid_amount_minor = amount_minor AND payment_reserved_minor = 0))
);

CREATE INDEX ix_acquire_order_store
    ON acquire_order (payee_merchant_id, store_id, created_at);

CREATE UNIQUE INDEX uk_acquire_order_merchant ON acquire_order (payee_merchant_id, merchant_order_no);

CREATE UNIQUE INDEX uk_acquire_order_admission ON acquire_order (admission_id);

CREATE INDEX ix_acquire_order_payee_page ON acquire_order (payee_merchant_id, created_at, id);

CREATE INDEX ix_acquire_order_due ON acquire_order (state, order_due_at, id);

CREATE TABLE acquire_order_contract_snapshot
(
    product_id          VARCHAR(64) COLLATE "C"  NOT NULL,
    id                  VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at          TIMESTAMP(6)             NOT NULL,
    updated_at          TIMESTAMP(6)             NOT NULL,
    order_id            VARCHAR(64) COLLATE "C"  NOT NULL,
    contract_id         VARCHAR(64) COLLATE "C"  NOT NULL,
    contract_revision   INT                      NOT NULL,
    contract_generation BIGINT                   NOT NULL,
    snapshot_hash       VARCHAR(128) COLLATE "C" NOT NULL,
    compiled_terms_hash VARCHAR(64) COLLATE "C"  NOT NULL,
    schema_version      INT                      NOT NULL,
    configuration       TEXT                     NOT NULL,
    payload_hash        VARCHAR(64) COLLATE "C"  NOT NULL,
    admission_digest    VARCHAR(64) COLLATE "C"  NOT NULL,
    CONSTRAINT pk_acquire_order_contract_snapshot PRIMARY KEY (id),
    CONSTRAINT ck_acquire_order_contract_snapshot_contract_revision
        CHECK (contract_revision > 0 AND contract_generation > 0 AND schema_version = 2)
);

CREATE UNIQUE INDEX uk_acquire_order_contract_snapshot_order ON acquire_order_contract_snapshot (order_id);

CREATE TABLE acquire_order_fee
(
    id                    VARCHAR(64) COLLATE "C" NOT NULL,
    created_at            TIMESTAMP(6)            NOT NULL,
    updated_at            TIMESTAMP(6)            NOT NULL,
    order_id              VARCHAR(64) COLLATE "C" NOT NULL,
    fee_type              VARCHAR(24) COLLATE "C" NOT NULL,
    currency              VARCHAR(3) COLLATE "C"  NOT NULL,
    base_amount_minor     BIGINT                  NOT NULL,
    fee_amount_minor      BIGINT                  NOT NULL,
    fee_rule_snapshot     TEXT                    NOT NULL,
    refund_basis_version  BIGINT                  NOT NULL DEFAULT 0,
    refund_basis_minor    BIGINT                  NOT NULL DEFAULT 0,
    adjusted_amount_minor BIGINT                  NOT NULL DEFAULT 0,
    state                 VARCHAR(32) COLLATE "C" NOT NULL,
    confirmed_at          TIMESTAMP(6)            NULL,
    row_version           BIGINT                  NOT NULL DEFAULT 0,
    CONSTRAINT pk_acquire_order_fee PRIMARY KEY (id),
    CONSTRAINT ck_acquire_order_fee_base_amount_minor
        CHECK (base_amount_minor > 0 AND fee_amount_minor >= 0 AND currency = 'CNY'),
    CONSTRAINT ck_acquire_order_fee_fee_type CHECK (fee_type = 'ORDER_AMOUNT' AND state IN ('INIT', 'CONFIRMED')),
    CONSTRAINT ck_acquire_order_fee_refund_basis_version CHECK (refund_basis_version >= 0 AND row_version >= 0),
    CONSTRAINT ck_acquire_order_fee_refund_basis_minor CHECK (refund_basis_minor >= 0 AND refund_basis_minor <= base_amount_minor),
    CONSTRAINT ck_acquire_order_fee_adjusted_amount_minor
        CHECK (adjusted_amount_minor >= 0 AND adjusted_amount_minor <= fee_amount_minor)
);

CREATE UNIQUE INDEX uk_acquire_order_fee_order_type ON acquire_order_fee (order_id, fee_type);

CREATE TABLE acquire_checkout_session
(
    id                VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at        TIMESTAMP(6)             NOT NULL,
    updated_at        TIMESTAMP(6)             NOT NULL,
    order_id          VARCHAR(64) COLLATE "C"  NOT NULL,
    payee_merchant_id VARCHAR(64) COLLATE "C"  NOT NULL,
    request_key       VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest    VARCHAR(64) COLLATE "C"  NOT NULL,
    token_hash        VARCHAR(64) COLLATE "C"  NOT NULL,
    token_nonce       VARCHAR(64) COLLATE "C"  NOT NULL,
    token_key_ref     VARCHAR(128) COLLATE "C" NOT NULL,
    token_key_version VARCHAR(64) COLLATE "C"  NOT NULL,
    state             VARCHAR(32) COLLATE "C"  NOT NULL,
    expires_at        TIMESTAMP(6)             NOT NULL,
    allowed_origin    VARCHAR(512) COLLATE "C" NULL,
    scope_snapshot    TEXT                     NOT NULL,
    row_version       BIGINT                   NOT NULL DEFAULT 0,
    CONSTRAINT pk_acquire_checkout_session PRIMARY KEY (id),
    CONSTRAINT ck_acquire_checkout_session_state CHECK (state IN ('INIT', 'ACTIVE', 'COMPLETED', 'CANCELLED', 'EXPIRED')),
    CONSTRAINT ck_acquire_checkout_session_row_version CHECK (row_version >= 0 AND date_trunc('second', expires_at) = expires_at),
    CONSTRAINT ck_acquire_checkout_session_allowed_origin CHECK (allowed_origin IS NOT NULL),
    revoked_at        TIMESTAMP(6)             NULL,
    CONSTRAINT ck_acquire_checkout_session_checkout_revocation_version CHECK (revoked_at IS NULL OR row_version > 0)
);

CREATE UNIQUE INDEX uk_acquire_checkout_session_request ON acquire_checkout_session (order_id, request_key);

CREATE UNIQUE INDEX uk_acquire_checkout_session_token ON acquire_checkout_session (token_hash);

CREATE INDEX ix_acquire_checkout_session_order ON acquire_checkout_session (order_id, state);

CREATE TABLE acquire_order_payment_allocation
(
    id                     VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at             TIMESTAMP(6)             NOT NULL,
    updated_at             TIMESTAMP(6)             NOT NULL,
    order_id               VARCHAR(64) COLLATE "C"  NOT NULL,
    payment_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    actor_scope            VARCHAR(128) COLLATE "C" NOT NULL,
    action_key             VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest         VARCHAR(64) COLLATE "C"  NOT NULL,
    caller_scope_hash      VARCHAR(64) COLLATE "C"  NOT NULL,
    amount_minor           BIGINT                   NOT NULL,
    currency               VARCHAR(3) COLLATE "C"   NOT NULL,
    state                  VARCHAR(32) COLLATE "C"  NOT NULL,
    payment_source_version BIGINT                   NOT NULL DEFAULT 0,
    intent_payload         TEXT                     NOT NULL,
    payload_hash           VARCHAR(64) COLLATE "C"  NOT NULL,
    row_version            BIGINT                   NOT NULL DEFAULT 0,
    CONSTRAINT pk_acquire_order_payment_allocation PRIMARY KEY (id),
    CONSTRAINT ck_acquire_order_payment_allocation_amount_minor CHECK (amount_minor > 0 AND currency = 'CNY'),
    CONSTRAINT ck_acquire_order_payment_allocation_state CHECK (state IN ('INIT', 'HELD', 'CONSUMED', 'RELEASED')),
    CONSTRAINT ck_acquire_order_payment_allocation_payment_source_version CHECK (payment_source_version >= 0 AND row_version >= 0)
);

CREATE UNIQUE INDEX uk_acquire_order_payment_allocation_payment ON acquire_order_payment_allocation (payment_id);

CREATE UNIQUE INDEX uk_acquire_order_payment_allocation_action
    ON acquire_order_payment_allocation (order_id, actor_scope, action_key);

CREATE INDEX ix_acquire_order_payment_allocation_order
    ON acquire_order_payment_allocation (order_id, state, payment_id);

CREATE TABLE acquire_order_payment_outcome
(
    id                     VARCHAR(64) COLLATE "C" NOT NULL,
    created_at             TIMESTAMP(6)            NOT NULL,
    updated_at             TIMESTAMP(6)            NOT NULL,
    allocation_id          VARCHAR(64) COLLATE "C" NOT NULL,
    order_id               VARCHAR(64) COLLATE "C" NOT NULL,
    payment_id             VARCHAR(64) COLLATE "C" NOT NULL,
    amount_minor           BIGINT                  NOT NULL,
    currency               VARCHAR(3) COLLATE "C"  NOT NULL,
    outcome_kind           VARCHAR(24) COLLATE "C" NOT NULL,
    payment_source_version BIGINT                  NOT NULL,
    evidence_id            VARCHAR(64) COLLATE "C" NOT NULL,
    execution_fenced       BOOLEAN                 NOT NULL,
    observed_at            TIMESTAMP(6)            NOT NULL,
    CONSTRAINT pk_acquire_order_payment_outcome PRIMARY KEY (id),
    CONSTRAINT ck_acquire_order_payment_outcome_amount_minor CHECK (amount_minor > 0 AND currency = 'CNY'),
    CONSTRAINT ck_acquire_order_payment_outcome_source CHECK (
        (outcome_kind = 'NOT_ACCEPTED' AND payment_source_version = 0)
            OR (outcome_kind IN ('SUCCEEDED', 'NO_COLLECTION') AND payment_source_version > 0)),
    CONSTRAINT ck_acquire_order_payment_outcome_fence CHECK (
        outcome_kind = 'SUCCEEDED' OR execution_fenced = TRUE)
);

CREATE UNIQUE INDEX uk_acquire_order_payment_outcome_allocation ON acquire_order_payment_outcome (allocation_id);

CREATE UNIQUE INDEX uk_acquire_order_payment_outcome_payment_id ON acquire_order_payment_outcome (payment_id);

CREATE INDEX ix_acquire_order_payment_outcome_order_id ON acquire_order_payment_outcome (order_id, payment_id);

CREATE TABLE acquire_order_close_intent
(
    id                VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at        TIMESTAMP(6)             NOT NULL,
    updated_at        TIMESTAMP(6)             NOT NULL,
    order_id          VARCHAR(64) COLLATE "C"  NOT NULL,
    payee_merchant_id VARCHAR(64) COLLATE "C"  NOT NULL,
    caller_scope_hash VARCHAR(64) COLLATE "C"  NOT NULL,
    request_key       VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest    VARCHAR(64) COLLATE "C"  NOT NULL,
    reason_code       VARCHAR(64) COLLATE "C"  NOT NULL,
    close_epoch       BIGINT                   NOT NULL,
    requested_at      TIMESTAMP(6)             NOT NULL,
    cursor_payment_id VARCHAR(64) COLLATE "C"  NOT NULL DEFAULT '',
    row_version       BIGINT                   NOT NULL DEFAULT 0,
    CONSTRAINT pk_acquire_order_close_intent PRIMARY KEY (id),
    CONSTRAINT ck_acquire_order_close_intent_close_epoch CHECK (close_epoch > 0 AND row_version >= 0)
);

CREATE UNIQUE INDEX uk_acquire_order_close_intent_order_id ON acquire_order_close_intent (order_id);

CREATE TABLE acquire_order_extension_receipt
(
    id                     VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at             TIMESTAMP(6)             NOT NULL,
    updated_at             TIMESTAMP(6)             NOT NULL,
    order_id               VARCHAR(64) COLLATE "C"  NOT NULL,
    caller_scope_hash      VARCHAR(64) COLLATE "C"  NOT NULL,
    request_key            VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest         VARCHAR(64) COLLATE "C"  NOT NULL,
    original_due_at        TIMESTAMP(6)             NOT NULL,
    previous_due_at        TIMESTAMP(6)             NOT NULL,
    requested_due_at       TIMESTAMP(6)             NOT NULL,
    expected_order_version BIGINT                   NOT NULL,
    deadline_version       BIGINT                   NOT NULL,
    applied_at             TIMESTAMP(6)             NOT NULL,
    CONSTRAINT pk_acquire_order_extension_receipt PRIMARY KEY (id),
    CONSTRAINT ck_acquire_order_extension_receipt_expected_order_version CHECK (expected_order_version >= 0 AND deadline_version > 1),
    CONSTRAINT ck_acquire_order_extension_receipt_previous_due_at
        CHECK (previous_due_at >= original_due_at AND requested_due_at > previous_due_at
        AND requested_due_at > applied_at)
);

CREATE UNIQUE INDEX uk_acquire_order_extension_receipt_request ON acquire_order_extension_receipt (order_id, request_key);

CREATE UNIQUE INDEX uk_acquire_order_extension_receipt_deadline
    ON acquire_order_extension_receipt (order_id, deadline_version);

CREATE TABLE acquire_payment_event_receipt
(
    id                VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_acquire_payment_event_receipt PRIMARY KEY,
    created_at        TIMESTAMP(6)            NOT NULL,
    updated_at        TIMESTAMP(6)            NOT NULL,
    delivery_id       VARCHAR(64) COLLATE "C" NOT NULL,
    business_event_id VARCHAR(64) COLLATE "C" NOT NULL,
    payment_id        VARCHAR(64) COLLATE "C" NOT NULL,
    order_id          VARCHAR(64) COLLATE "C" NOT NULL,
    allocation_id     VARCHAR(64) COLLATE "C" NOT NULL,
    payment_version   BIGINT                  NOT NULL,
    evidence_id       VARCHAR(64) COLLATE "C" NOT NULL,
    request_digest    VARCHAR(64) COLLATE "C" NOT NULL,
    caller_service_id VARCHAR(64) COLLATE "C" NOT NULL,
    order_version     BIGINT                  NOT NULL,
    accepted_at       TIMESTAMP(6)            NOT NULL,
    CONSTRAINT ck_acquire_payment_event_receipt_payment_version CHECK (payment_version > 0 AND order_version >= 0)
);

CREATE UNIQUE INDEX uk_acquire_payment_event_receipt_delivery ON acquire_payment_event_receipt (delivery_id);

CREATE INDEX ix_acquire_payment_event_receipt_payment_id
    ON acquire_payment_event_receipt (payment_id, payment_version, business_event_id);

CREATE TABLE acquire_fee_adjustment
(
    id                        VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_acquire_fee_adjustment PRIMARY KEY,
    created_at                TIMESTAMP(6)             NOT NULL,
    updated_at                TIMESTAMP(6)             NOT NULL,
    order_id                  VARCHAR(64) COLLATE "C"  NOT NULL,
    fee_id                    VARCHAR(64) COLLATE "C"  NOT NULL,
    trigger_key               VARCHAR(128) COLLATE "C" NOT NULL,
    source_event_id           VARCHAR(64) COLLATE "C"  NOT NULL,
    source_version            BIGINT                   NOT NULL,
    adjustment_minor          BIGINT                   NOT NULL,
    currency                  VARCHAR(3) COLLATE "C"   NOT NULL,
    cumulative_refunded_minor BIGINT                   NOT NULL,
    rule_snapshot             TEXT                     NOT NULL,
    applied_at                TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_acquire_fee_adjustment_adjustment_minor CHECK (adjustment_minor > 0 AND currency = 'CNY' AND source_version > 0 AND
           cumulative_refunded_minor > 0),
    CONSTRAINT ck_acquire_fee_adjustment_rule_snapshot
        CHECK (rule_snapshot:: json IS NOT NULL AND OCTET_LENGTH(rule_snapshot) <= 32768)
);

CREATE UNIQUE INDEX uk_acquire_fee_adjustment_adjust_trigger ON acquire_fee_adjustment (fee_id, trigger_key);

CREATE INDEX ix_acquire_fee_adjustment_adjust_order ON acquire_fee_adjustment (order_id, created_at, id);

CREATE TABLE acquire_merchant_notification_delivery
(
    id                    VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at            TIMESTAMP(6)             NOT NULL,
    updated_at            TIMESTAMP(6)             NOT NULL,
    event_id              VARCHAR(64) COLLATE "C"  NOT NULL,
    order_id              VARCHAR(64) COLLATE "C"  NOT NULL,
    payee_merchant_id     VARCHAR(64) COLLATE "C"  NOT NULL,
    event_type            VARCHAR(64) COLLATE "C"  NOT NULL,
    aggregate_id          VARCHAR(64) COLLATE "C"  NOT NULL,
    source_version        BIGINT                   NOT NULL,
    body                  TEXT                     NOT NULL,
    body_digest           VARCHAR(64) COLLATE "C"  NOT NULL,
    target_ref            VARCHAR(128) COLLATE "C" NOT NULL,
    signing_identity_ref  VARCHAR(128) COLLATE "C" NOT NULL,
    timeout_millis        INT                      NOT NULL,
    retry_initial_seconds BIGINT                   NOT NULL,
    retry_multiplier      DECIMAL(38, 18)          NOT NULL,
    retry_maximum_seconds BIGINT                   NOT NULL,
    retry_max_attempts    INT                      NOT NULL,
    retry_window_seconds  BIGINT                   NOT NULL,
    occurred_at           TIMESTAMP(6)             NOT NULL,
    expires_at            TIMESTAMP(6)             NOT NULL,
    next_attempt_at       TIMESTAMP(6)             NOT NULL,
    attempt_count         INT                      NOT NULL DEFAULT 0,
    state                 VARCHAR(32) COLLATE "C"  NOT NULL,
    route_fingerprint     VARCHAR(64) COLLATE "C"  NULL,
    acknowledged_at       TIMESTAMP(6)             NULL,
    row_version           BIGINT                   NOT NULL DEFAULT 0,
    CONSTRAINT pk_acquire_merchant_notification_delivery PRIMARY KEY (id),
    CONSTRAINT ck_acquire_merchant_notification_delivery_source_version CHECK (source_version > 0 AND row_version >= 0),
    CONSTRAINT ck_acquire_merchant_notification_delivery_attempt_count
        CHECK (attempt_count >= 0 AND attempt_count <= retry_max_attempts AND retry_max_attempts > 0),
    CONSTRAINT ck_acquire_merchant_notification_delivery_timeout_millis
        CHECK (timeout_millis > 0 AND retry_initial_seconds > 0 AND retry_multiplier >= 1
        AND retry_maximum_seconds >= retry_initial_seconds AND retry_window_seconds > 0),
    CONSTRAINT ck_acquire_merchant_notification_delivery_expires_at CHECK (expires_at > occurred_at),
    CONSTRAINT ck_acquire_merchant_notification_delivery_state CHECK (state IN ('INIT', 'PENDING', 'ACKED', 'EXHAUSTED')),
    CONSTRAINT ck_acquire_merchant_notification_delivery_ack_time
        CHECK ((state = 'ACKED' AND acknowledged_at IS NOT NULL) OR (state <> 'ACKED' AND acknowledged_at IS NULL))
);

CREATE UNIQUE INDEX uk_acquire_merchant_notification_delivery_event_target
    ON acquire_merchant_notification_delivery (event_id, target_ref);

CREATE INDEX ix_acquire_merchant_notification_delivery_order
    ON acquire_merchant_notification_delivery (order_id, occurred_at, id);

CREATE INDEX ix_acquire_merchant_notification_delivery_pending
    ON acquire_merchant_notification_delivery (state, next_attempt_at, id);

CREATE INDEX ix_acquire_merchant_notification_delivery_payee_merchant_id
    ON acquire_merchant_notification_delivery (payee_merchant_id, occurred_at, id);

CREATE TABLE acquire_merchant_notification_wake_receipt
(
    id                VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at        TIMESTAMP(6)             NOT NULL,
    updated_at        TIMESTAMP(6)             NOT NULL,
    delivery_id       VARCHAR(64) COLLATE "C"  NOT NULL,
    event_id          VARCHAR(64) COLLATE "C"  NOT NULL,
    request_key       VARCHAR(128) COLLATE "C" NOT NULL,
    caller_scope_hash VARCHAR(64) COLLATE "C"  NOT NULL,
    principal_type    VARCHAR(24) COLLATE "C"  NOT NULL,
    principal_id      VARCHAR(128) COLLATE "C" NOT NULL,
    reason            VARCHAR(500) COLLATE "C" NOT NULL,
    request_digest    VARCHAR(64) COLLATE "C"  NOT NULL,
    result            VARCHAR(32) COLLATE "C"  NOT NULL,
    attempt_count     INT                      NOT NULL,
    delivery_version  BIGINT                   NOT NULL,
    native_task_id    VARCHAR(64) COLLATE "C"  NULL,
    accepted_at       TIMESTAMP(6)             NOT NULL,
    CONSTRAINT pk_acquire_merchant_notification_wake_receipt PRIMARY KEY (id),
    CONSTRAINT ck_acquire_merchant_notification_wake_receipt_principal_type CHECK (principal_type = 'SERVICE'),
    CONSTRAINT ck_acquire_merchant_notification_wake_receipt_attempt_count CHECK (attempt_count >= 0 AND delivery_version >= 0),
    CONSTRAINT ck_acquire_merchant_notification_wake_receipt_result CHECK (result IN
           ('REGISTERED', 'RETRIED', 'RESCHEDULED', 'PENDING', 'RUNNING', 'WAITING', 'ACKED', 'EXHAUSTED', 'EXPIRED'))
);

CREATE UNIQUE INDEX uk_acquire_merchant_notification_wake_receipt_request
    ON acquire_merchant_notification_wake_receipt (caller_scope_hash, request_key);

CREATE INDEX ix_acquire_merchant_notification_wake_receipt_delivery
    ON acquire_merchant_notification_wake_receipt (delivery_id, accepted_at, id);

CREATE TABLE acquire_checkout_session_revocation_receipt
(
    id                VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at        TIMESTAMP(6)             NOT NULL,
    updated_at        TIMESTAMP(6)             NOT NULL,
    session_id        VARCHAR(64) COLLATE "C"  NOT NULL,
    order_id          VARCHAR(64) COLLATE "C"  NOT NULL,
    request_key       VARCHAR(128) COLLATE "C" NOT NULL,
    caller_scope_hash VARCHAR(64) COLLATE "C"  NOT NULL,
    request_digest    VARCHAR(64) COLLATE "C"  NOT NULL,
    reason            VARCHAR(500) COLLATE "C" NOT NULL,
    newly_revoked     BOOLEAN                  NOT NULL,
    before_version    BIGINT                   NOT NULL,
    session_version   BIGINT                   NOT NULL,
    revoked_at        TIMESTAMP(6)             NOT NULL,
    accepted_at       TIMESTAMP(6)             NOT NULL,
    CONSTRAINT pk_acquire_checkout_session_revocation_receipt PRIMARY KEY (id),
    CONSTRAINT ck_acquire_checkout_session_revocation_receipt_before_version CHECK (before_version >= 0 AND session_version > 0),
    CONSTRAINT ck_acquire_checkout_session_revocation_receipt_newly_revoked CHECK ((newly_revoked = TRUE AND session_version - before_version = 1)
        OR (newly_revoked = FALSE AND session_version = before_version))
);

CREATE UNIQUE INDEX uk_acquire_checkout_session_revocation_receipt_request
    ON acquire_checkout_session_revocation_receipt (caller_scope_hash, request_key);

CREATE INDEX ix_acquire_checkout_session_revocation_receipt_history
    ON acquire_checkout_session_revocation_receipt (session_id, accepted_at, id);

CREATE TABLE acquire_allocation_recovery_cursor
(
    id         VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_acquire_allocation_recovery_cursor PRIMARY KEY,
    created_at TIMESTAMP(6)            NOT NULL,
    updated_at TIMESTAMP(6)            NOT NULL,
    order_id   VARCHAR(64) COLLATE "C" NOT NULL,
    generation BIGINT                  NOT NULL,
    due_at     TIMESTAMP(6)            NOT NULL,
    completed  BOOLEAN                 NOT NULL DEFAULT FALSE,
    CONSTRAINT ck_acquire_allocation_recovery_cursor_generation CHECK (generation >= 0)
);

CREATE INDEX ix_acquire_allocation_recovery_cursor_order ON acquire_allocation_recovery_cursor (order_id);

CREATE TABLE acquire_recovery_retry_receipt
(
    id                       VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_acquire_recovery_retry_receipt PRIMARY KEY,
    created_at               TIMESTAMP(6)             NOT NULL,
    updated_at               TIMESTAMP(6)             NOT NULL,
    request_key              VARCHAR(128) COLLATE "C" NOT NULL,
    caller_scope_hash        VARCHAR(64) COLLATE "C"  NOT NULL,
    caller_service_id        VARCHAR(64) COLLATE "C"  NOT NULL,
    request_digest           VARCHAR(64) COLLATE "C"  NOT NULL,
    kind                     VARCHAR(32) COLLATE "C"  NOT NULL,
    subject_id               VARCHAR(64) COLLATE "C"  NOT NULL,
    generation               BIGINT                   NOT NULL,
    order_id                 VARCHAR(64) COLLATE "C"  NOT NULL,
    native_task_id           VARCHAR(64) COLLATE "C"  NOT NULL,
    expected_attempts        INT                      NOT NULL,
    expected_next_execute_at TIMESTAMP(6)             NOT NULL,
    reason                   VARCHAR(500) COLLATE "C" NOT NULL,
    result                   VARCHAR(32) COLLATE "C"  NOT NULL,
    accepted_at              TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_acquire_recovery_retry_receipt_generation CHECK (generation >= 0 AND expected_attempts > 0),
    CONSTRAINT ck_acquire_recovery_retry_receipt_kind CHECK (kind IN ('PAYMENT_ALLOCATION', 'ORDER_DEADLINE', 'ORDER_CLOSURE', 'REFUND_DISPATCH', 'REFUND_LIMIT_RESTORE', 'REFUND_PROJECTION')),
    CONSTRAINT ck_acquire_recovery_retry_receipt_deadline_generation CHECK (kind <> 'ORDER_DEADLINE' OR generation > 0),
    CONSTRAINT ck_acquire_recovery_retry_receipt_result CHECK (result IN ('RETRIED', 'NO_LONGER_NEEDED'))
);

CREATE UNIQUE INDEX uk_acquire_recovery_retry_receipt_caller_scope_hash
    ON acquire_recovery_retry_receipt (caller_scope_hash, request_key);

CREATE INDEX ix_acquire_recovery_retry_receipt_order ON acquire_recovery_retry_receipt (order_id, accepted_at);

CREATE TABLE acquire_payment_refund_capacity
(
    payment_id           VARCHAR(64) COLLATE "C"
        CONSTRAINT pk_acquire_payment_refund_capacity PRIMARY KEY,
    order_id             VARCHAR(64) COLLATE "C" NOT NULL,
    payment_amount_minor BIGINT                  NOT NULL
        CONSTRAINT ck_acquire_payment_refund_capacity_payment_amount_minor CHECK (payment_amount_minor > 0),
    created_at           TIMESTAMP(6)            NOT NULL,
    updated_at           TIMESTAMP(6)            NOT NULL,
    paid_at              TIMESTAMP(6)            NOT NULL,
    payment_evidence     TEXT                    NOT NULL,
    refunded_minor       BIGINT                  NOT NULL DEFAULT 0,
    reserved_minor       BIGINT                  NOT NULL DEFAULT 0,
    row_version          BIGINT                  NOT NULL DEFAULT 0
        CONSTRAINT ck_acquire_payment_refund_capacity_row_version CHECK (row_version >= 0),
    CONSTRAINT ck_acquire_payment_refund_capacity_refunded_minor CHECK (refunded_minor >= 0 AND reserved_minor >= 0
        AND refunded_minor <= payment_amount_minor AND reserved_minor <= payment_amount_minor - refunded_minor)
);
CREATE INDEX ix_acquire_payment_refund_capacity_order
    ON acquire_payment_refund_capacity (order_id, paid_at, payment_id);

CREATE TABLE acquire_refund_request
(
    id                 VARCHAR(64) COLLATE "C"
        CONSTRAINT pk_acquire_refund_request PRIMARY KEY,
    order_id           VARCHAR(64) COLLATE "C"  NOT NULL,
    payee_merchant_id  VARCHAR(64) COLLATE "C"  NOT NULL,
    store_id VARCHAR(64) COLLATE "C",
    store_code VARCHAR(64) COLLATE "C",
    store_name VARCHAR(128) COLLATE "C",
    merchant_code VARCHAR(64) COLLATE "C",
    merchant_name VARCHAR(200) COLLATE "C",
    routing_profile_ref VARCHAR(128) COLLATE "C",
    merchant_refund_no VARCHAR(64) COLLATE "C"  NOT NULL,
    amount_minor       BIGINT                   NOT NULL
        CONSTRAINT ck_acquire_refund_request_amount_minor CHECK (amount_minor > 0),
    currency           VARCHAR(3) COLLATE "C"   NOT NULL
        CONSTRAINT ck_acquire_refund_request_currency CHECK (currency = 'CNY'),
    reason_code        VARCHAR(64) COLLATE "C"  NOT NULL,
    applicant          VARCHAR(192) COLLATE "C" NOT NULL,
    compensates_request_id VARCHAR(64) COLLATE "C",
    request_digest     VARCHAR(64) COLLATE "C"  NOT NULL,
    state              VARCHAR(32) COLLATE "C"  NOT NULL
        CONSTRAINT ck_acquire_refund_request_state CHECK (state IN ('INIT','PROCESSING','SUCCEEDED','PARTIAL_SUCCEEDED','FAILED')),
    succeeded_minor    BIGINT                   NOT NULL DEFAULT 0,
    failed_minor       BIGINT                   NOT NULL DEFAULT 0,
    unknown_count      INT                      NOT NULL DEFAULT 0
        CONSTRAINT ck_acquire_refund_request_unknown_count CHECK (unknown_count >= 0),
    created_at         TIMESTAMP(6)             NOT NULL,
    updated_at         TIMESTAMP(6)             NOT NULL,
    row_version        BIGINT                   NOT NULL DEFAULT 0
        CONSTRAINT ck_acquire_refund_request_row_version CHECK (row_version >= 0),
    CONSTRAINT ck_acquire_refund_request_succeeded_minor CHECK (succeeded_minor >= 0 AND failed_minor >= 0
        AND succeeded_minor <= amount_minor AND failed_minor <= amount_minor - succeeded_minor),
    CONSTRAINT ck_acquire_refund_request_terminal_amount CHECK (
        CASE state
            WHEN 'SUCCEEDED' THEN succeeded_minor = amount_minor AND unknown_count = 0
            WHEN 'FAILED' THEN failed_minor = amount_minor AND unknown_count = 0
            WHEN 'PARTIAL_SUCCEEDED' THEN succeeded_minor > 0 AND failed_minor > 0
                AND succeeded_minor = amount_minor - failed_minor AND unknown_count = 0
            ELSE TRUE
        END)
);

CREATE INDEX ix_acquire_refund_request_store
    ON acquire_refund_request (payee_merchant_id, store_id, created_at);
CREATE UNIQUE INDEX uk_acquire_refund_request_compensation
    ON acquire_refund_request (compensates_request_id) WHERE compensates_request_id IS NOT NULL;
CREATE UNIQUE INDEX uk_acquire_refund_request_merchant_no
    ON acquire_refund_request (payee_merchant_id, merchant_refund_no);

CREATE TABLE acquire_refund_allocation_plan
(
    id                 VARCHAR(64) COLLATE "C"
        CONSTRAINT pk_acquire_refund_allocation_plan PRIMARY KEY,
    refund_request_id  VARCHAR(64) COLLATE "C" NOT NULL,
    payment_id         VARCHAR(64) COLLATE "C" NOT NULL,
    sequence_no        INT                     NOT NULL
        CONSTRAINT ck_acquire_refund_allocation_plan_sequence_no CHECK (sequence_no > 0),
    amount_minor       BIGINT                  NOT NULL
        CONSTRAINT ck_acquire_refund_allocation_plan_amount_minor CHECK (amount_minor > 0),
    state              VARCHAR(32) COLLATE "C" NOT NULL
        CONSTRAINT ck_acquire_refund_allocation_plan_state CHECK (state IN ('INIT','PROCESSING','UNKNOWN','SUCCEEDED','FAILED')),
    created_at         TIMESTAMP(6)            NOT NULL,
    updated_at         TIMESTAMP(6)            NOT NULL,
    row_version        BIGINT                  NOT NULL DEFAULT 0
        CONSTRAINT ck_acquire_refund_allocation_plan_row_version CHECK (row_version >= 0),
    execution_id       VARCHAR(64) COLLATE "C",
    execution_version  BIGINT                  NOT NULL DEFAULT -1,
    evidence_id        VARCHAR(64) COLLATE "C",
    succeeded_at       TIMESTAMP(6),
    CONSTRAINT ck_acquire_refund_allocation_plan_success_time CHECK ((state = 'SUCCEEDED') = (succeeded_at IS NOT NULL)),
    CONSTRAINT ck_acquire_refund_allocation_plan_terminal_evidence CHECK ((state IN ('SUCCEEDED', 'FAILED')) = (evidence_id IS NOT NULL)),
    CONSTRAINT ck_acquire_refund_allocation_plan_terminal_version CHECK (state NOT IN ('SUCCEEDED', 'FAILED') OR execution_version > 0),
    CONSTRAINT ck_acquire_refund_allocation_plan_execution_id CHECK ((execution_id IS NULL AND execution_version = -1 AND state = 'INIT')
        OR (execution_id IS NOT NULL AND execution_version >= 0))
);
CREATE UNIQUE INDEX uk_acquire_refund_allocation_plan_sequence
    ON acquire_refund_allocation_plan (refund_request_id, sequence_no);
CREATE UNIQUE INDEX uk_acquire_refund_allocation_plan_execution ON acquire_refund_allocation_plan (execution_id);

CREATE TABLE acquire_order_refund_summary
(
    order_id        VARCHAR(64) COLLATE "C"
        CONSTRAINT pk_acquire_order_refund_summary PRIMARY KEY,
    refunded_minor  BIGINT       NOT NULL DEFAULT 0
        CONSTRAINT ck_acquire_order_refund_summary_refunded_minor CHECK (refunded_minor >= 0),
    reserved_minor  BIGINT       NOT NULL DEFAULT 0
        CONSTRAINT ck_acquire_order_refund_summary_reserved_minor CHECK (reserved_minor >= 0),
    created_at      TIMESTAMP(6) NOT NULL,
    updated_at      TIMESTAMP(6) NOT NULL,
    row_version     BIGINT       NOT NULL DEFAULT 0
        CONSTRAINT ck_acquire_order_refund_summary_row_version CHECK (row_version >= 0)
);
