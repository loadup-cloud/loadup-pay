-- PostgreSQL initial schema; all historical changes are folded into the table definitions.

CREATE TABLE payment_parent_gate
(
    id                VARCHAR(64) COLLATE "C" NOT NULL,
    created_at        TIMESTAMP(6)            NOT NULL,
    updated_at        TIMESTAMP(6)            NOT NULL,
    order_id          VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id VARCHAR(64) COLLATE "C" NOT NULL,
    caller_service_id VARCHAR(64) COLLATE "C" NOT NULL,
    state             VARCHAR(32) COLLATE "C" NOT NULL,
    close_epoch       BIGINT                  NOT NULL DEFAULT 0,
    row_version       BIGINT                  NOT NULL DEFAULT 0,
    CONSTRAINT pk_payment_parent_gate PRIMARY KEY (id),
    CONSTRAINT ck_payment_parent_gate_state CHECK (state IN ('INIT', 'OPEN', 'FENCED')),
    CONSTRAINT ck_payment_parent_gate_close_epoch
        CHECK ((state = 'FENCED' AND close_epoch > 0) OR (state <> 'FENCED' AND close_epoch = 0)),
    CONSTRAINT ck_payment_parent_gate_row_version CHECK (row_version >= 0)
);

CREATE UNIQUE INDEX uk_payment_parent_gate_order_id ON payment_parent_gate (order_id);

CREATE TABLE payment_gate
(
    id                VARCHAR(64) COLLATE "C" NOT NULL,
    created_at        TIMESTAMP(6)            NOT NULL,
    updated_at        TIMESTAMP(6)            NOT NULL,
    order_id          VARCHAR(64) COLLATE "C" NOT NULL,
    payment_id        VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id VARCHAR(64) COLLATE "C" NOT NULL,
    caller_service_id VARCHAR(64) COLLATE "C" NOT NULL,
    state             VARCHAR(32) COLLATE "C" NOT NULL,
    fence_epoch       BIGINT                  NOT NULL DEFAULT 0,
    reason_code       VARCHAR(64) COLLATE "C" NULL,
    row_version       BIGINT                  NOT NULL DEFAULT 0,
    CONSTRAINT pk_payment_gate PRIMARY KEY (id),
    CONSTRAINT ck_payment_gate_state CHECK (state IN ('INIT', 'OPEN', 'FENCED')),
    CONSTRAINT ck_payment_gate_fence_epoch
        CHECK ((state = 'FENCED' AND fence_epoch > 0) OR (state <> 'FENCED' AND fence_epoch = 0)),
    CONSTRAINT ck_payment_gate_row_version CHECK (row_version >= 0)
);

CREATE UNIQUE INDEX uk_payment_gate_payment_id ON payment_gate (payment_id);

CREATE INDEX ix_payment_gate_order ON payment_gate (order_id);

CREATE TABLE payment_order
(
    id                    VARCHAR(64) COLLATE "C" NOT NULL,
    created_at            TIMESTAMP(6)            NOT NULL,
    updated_at            TIMESTAMP(6)            NOT NULL,
    order_id              VARCHAR(64) COLLATE "C" NOT NULL,
    allocation_id         VARCHAR(64) COLLATE "C" NOT NULL,
    admission_id          VARCHAR(64) COLLATE "C" NOT NULL,
    payee_merchant_id     VARCHAR(64) COLLATE "C" NOT NULL,
    store_id VARCHAR(64) COLLATE "C",
    store_code VARCHAR(64) COLLATE "C",
    store_name VARCHAR(128) COLLATE "C",
    merchant_code VARCHAR(64) COLLATE "C",
    merchant_name VARCHAR(200) COLLATE "C",
    routing_profile_ref VARCHAR(128) COLLATE "C",
    amount_minor          BIGINT                  NOT NULL,
    currency              VARCHAR(3) COLLATE "C"  NOT NULL,
    request_digest        VARCHAR(64) COLLATE "C" NOT NULL,
    caller_service_id     VARCHAR(64) COLLATE "C" NOT NULL,
    state                 VARCHAR(32) COLLATE "C" NOT NULL,
    active_attempt_id     VARCHAR(64) COLLATE "C" NULL,
    successful_attempt_id VARCHAR(64) COLLATE "C" NULL,
    limit_operation_id    VARCHAR(64) COLLATE "C" NOT NULL,
    initiated_at          TIMESTAMP(6)            NOT NULL,
    first_unknown_at      TIMESTAMP(6)            NULL,
    succeeded_at          TIMESTAMP(6)            NULL,
    terminal_evidence_id  VARCHAR(64) COLLATE "C" NULL,
    intent_payload        TEXT                    NOT NULL,
    payload_hash          VARCHAR(64) COLLATE "C" NOT NULL,
    row_version           BIGINT                  NOT NULL DEFAULT 0,
    CONSTRAINT pk_payment_order PRIMARY KEY (id),
    CONSTRAINT ck_payment_order_amount_minor CHECK (amount_minor > 0 AND currency = 'CNY'),
    CONSTRAINT ck_payment_order_state
        CHECK (state IN ('INIT', 'PROCESSING', 'UNKNOWN', 'CLOSING', 'SUCCEEDED', 'FAILED', 'CLOSED')),
    CONSTRAINT ck_payment_order_unknown_time CHECK (state NOT IN ('UNKNOWN', 'CLOSING') OR first_unknown_at IS NOT NULL),
    CONSTRAINT ck_payment_order_success_evidence
        CHECK ((state = 'SUCCEEDED' AND successful_attempt_id IS NOT NULL AND active_attempt_id IS NOT NULL AND
            active_attempt_id = successful_attempt_id)
        OR (state <> 'SUCCEEDED' AND successful_attempt_id IS NULL)),
    CONSTRAINT ck_payment_order_initial_attempt
        CHECK (state <> 'INIT' OR (active_attempt_id IS NULL AND successful_attempt_id IS NULL)),
    CONSTRAINT ck_payment_order_row_version CHECK (row_version >= 0),
    CONSTRAINT ck_payment_order_no_collection CHECK (
        state NOT IN ('CLOSED', 'FAILED') OR terminal_evidence_id IS NOT NULL),
    CONSTRAINT ck_payment_order_success_fact
        CHECK ((state = 'SUCCEEDED' AND succeeded_at IS NOT NULL AND terminal_evidence_id IS NOT NULL)
            OR (state <> 'SUCCEEDED' AND succeeded_at IS NULL))
);

CREATE INDEX ix_payment_order_store
    ON payment_order (payee_merchant_id, store_id, created_at);

CREATE UNIQUE INDEX uk_payment_order_allocation ON payment_order (allocation_id);

CREATE UNIQUE INDEX uk_payment_order_limit_op ON payment_order (limit_operation_id);

CREATE INDEX ix_payment_order_acquire_order ON payment_order (order_id, id);

CREATE INDEX ix_payment_order_payee_page ON payment_order (payee_merchant_id, created_at, id);

CREATE TABLE payment_control_receipt
(
    id                        VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at                TIMESTAMP(6)             NOT NULL,
    updated_at                TIMESTAMP(6)             NOT NULL,
    kind                      VARCHAR(32) COLLATE "C"  NOT NULL,
    target_id                 VARCHAR(64) COLLATE "C"  NOT NULL,
    order_id                  VARCHAR(64) COLLATE "C"  NOT NULL,
    payee_merchant_id         VARCHAR(64) COLLATE "C"  NOT NULL,
    caller_service_id         VARCHAR(64) COLLATE "C"  NOT NULL,
    request_key               VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest            VARCHAR(64) COLLATE "C"  NOT NULL,
    requested_epoch           BIGINT                   NOT NULL,
    reason_code               VARCHAR(64) COLLATE "C"  NULL,
    no_collection_evidence_id VARCHAR(64) COLLATE "C"  NULL,
    CONSTRAINT pk_payment_control_receipt PRIMARY KEY (id),
    CONSTRAINT ck_payment_control_receipt_kind CHECK (kind IN ('PARENT_FENCE', 'PAYMENT_CLOSE') AND requested_epoch > 0),
    CONSTRAINT ck_payment_control_receipt_target
        CHECK ((kind = 'PARENT_FENCE' AND target_id = order_id AND reason_code IS NULL AND
            no_collection_evidence_id IS NULL)
        OR (kind = 'PAYMENT_CLOSE' AND reason_code IS NOT NULL))
);

CREATE UNIQUE INDEX uk_payment_control_receipt_request ON payment_control_receipt (kind, target_id, request_key);

CREATE INDEX ix_payment_control_receipt_proof
    ON payment_control_receipt (target_id, kind, no_collection_evidence_id);

CREATE TABLE payment_input
(
    id                 VARCHAR(64) COLLATE "C"  NOT NULL,
    created_at         TIMESTAMP(6)             NOT NULL,
    updated_at         TIMESTAMP(6)             NOT NULL,
    payment_id         VARCHAR(64) COLLATE "C"  NOT NULL,
    order_id           VARCHAR(64) COLLATE "C"  NOT NULL,
    allocation_id      VARCHAR(64) COLLATE "C"  NOT NULL,
    payee_merchant_id  VARCHAR(64) COLLATE "C"  NOT NULL,
    amount_minor       BIGINT                   NOT NULL,
    currency           VARCHAR(3) COLLATE "C"   NOT NULL,
    input_key          VARCHAR(128) COLLATE "C" NOT NULL,
    channel            VARCHAR(32) COLLATE "C"  NOT NULL,
    method             VARCHAR(24) COLLATE "C"  NOT NULL,
    caller_service_id  VARCHAR(64) COLLATE "C"  NOT NULL,
    fingerprint_key_id VARCHAR(64) COLLATE "C"  NOT NULL,
    input_digest       VARCHAR(64) COLLATE "C"  NOT NULL,
    encryption_key     VARCHAR(128) COLLATE "C" NOT NULL,
    encryption_version INT                      NOT NULL,
    ciphertext         TEXT,
    redacted_at        TIMESTAMP(6),
    prepared_at        TIMESTAMP(6)             NOT NULL,
    expires_at         TIMESTAMP(6)             NOT NULL,
    state              VARCHAR(32) COLLATE "C"  NOT NULL,
    bound_attempt_id   VARCHAR(64) COLLATE "C"  NULL,
    row_version        BIGINT                   NOT NULL DEFAULT 0,
    CONSTRAINT pk_payment_input PRIMARY KEY (id),
    CONSTRAINT ck_payment_input_amount_minor CHECK (amount_minor > 0 AND currency = 'CNY'),
    CONSTRAINT ck_payment_input_redaction CHECK (
        (redacted_at IS NULL AND ciphertext IS NOT NULL)
        OR (redacted_at IS NOT NULL AND ciphertext IS NULL AND redacted_at >= expires_at)),
    CONSTRAINT ck_payment_input_method CHECK (method IN ('PAYMENT_CODE', 'JSAPI', 'H5')),
    CONSTRAINT ck_payment_input_expires_at CHECK (expires_at > prepared_at AND encryption_version > 0),
    CONSTRAINT ck_payment_input_state CHECK ((state = 'INIT' AND bound_attempt_id IS NULL AND row_version = 0)
        OR (state = 'BOUND' AND bound_attempt_id IS NOT NULL AND row_version = 1))
);

CREATE UNIQUE INDEX uk_payment_input_payment ON payment_input (payment_id);

CREATE INDEX ix_payment_input_expiry ON payment_input (expires_at, id) WHERE redacted_at IS NULL;

CREATE TABLE payment_channel_merchant_binding
(
    id                  VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_payment_channel_merchant_binding PRIMARY KEY,
    created_at          TIMESTAMP(6)            NOT NULL,
    updated_at          TIMESTAMP(6)            NOT NULL,
    payee_merchant_id   VARCHAR(64) COLLATE "C" NOT NULL,
    binding_code        VARCHAR(64) COLLATE "C" NOT NULL,
    channel             VARCHAR(32) COLLATE "C" NOT NULL,
    access_mode         VARCHAR(24) COLLATE "C" NOT NULL,
    state               VARCHAR(32) COLLATE "C" NOT NULL,
    current_revision_id VARCHAR(64) COLLATE "C" NOT NULL,
    current_revision    INT                     NOT NULL,
    priority            INT                     NOT NULL,
    row_version         BIGINT                  NOT NULL,
    CONSTRAINT ck_payment_channel_merchant_binding_channel CHECK (channel IN ('ALIPAY', 'WECHAT', 'UNIONPAY')),
    CONSTRAINT ck_payment_channel_merchant_binding_access_mode CHECK (access_mode IN ('DIRECT', 'SERVICE_PROVIDER')),
    CONSTRAINT ck_payment_channel_merchant_binding_state CHECK (state IN ('ACTIVE', 'SUSPENDED', 'REVOKED')),
    CONSTRAINT ck_payment_channel_merchant_binding_current_revision
        CHECK (current_revision > 0 AND row_version > 0 AND priority BETWEEN 0 AND 1000000)
);

CREATE UNIQUE INDEX uk_payment_channel_merchant_binding_code
    ON payment_channel_merchant_binding (payee_merchant_id, binding_code);

CREATE INDEX ix_payment_channel_merchant_binding_route
    ON payment_channel_merchant_binding (payee_merchant_id, channel, access_mode, state, id);

CREATE TABLE payment_channel_binding_revision
(
    id                   VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_channel_binding_revision PRIMARY KEY,
    created_at           TIMESTAMP(6)             NOT NULL,
    updated_at           TIMESTAMP(6)             NOT NULL,
    binding_id           VARCHAR(64) COLLATE "C"  NOT NULL,
    revision             INT                      NOT NULL,
    payee_merchant_id    VARCHAR(64) COLLATE "C"  NOT NULL,
    channel              VARCHAR(32) COLLATE "C"  NOT NULL,
    access_mode          VARCHAR(24) COLLATE "C"  NOT NULL,
    account_scope_hash   VARCHAR(64) COLLATE "C"  NOT NULL,
    credential_reference VARCHAR(128) COLLATE "C" NOT NULL,
    credential_version   VARCHAR(64) COLLATE "C"  NOT NULL,
    identity_payload     TEXT                     NOT NULL,
    identity_hash        VARCHAR(64) COLLATE "C"  NOT NULL,
    payment_code_enabled BOOLEAN                  NOT NULL,
    jsapi_enabled        BOOLEAN                  NOT NULL,
    qr_code_enabled      BOOLEAN                  NOT NULL,
    h5_enabled           BOOLEAN                  NOT NULL,
    caller_service_id    VARCHAR(64) COLLATE "C"  NOT NULL,
    published_at         TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_payment_channel_binding_revision_number CHECK (revision > 0 AND channel IN ('ALIPAY', 'WECHAT', 'UNIONPAY')),
    CONSTRAINT ck_payment_channel_binding_revision_access_mode CHECK (access_mode IN ('DIRECT', 'SERVICE_PROVIDER')),
    CONSTRAINT ck_payment_channel_binding_revision_payment_code_enabled CHECK (payment_code_enabled OR jsapi_enabled OR h5_enabled OR qr_code_enabled)
);

CREATE UNIQUE INDEX uk_payment_channel_binding_revision_number ON payment_channel_binding_revision (binding_id, revision);

CREATE TABLE payment_channel_binding_change_receipt
(
    id                  VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_channel_binding_change_receipt PRIMARY KEY,
    created_at          TIMESTAMP(6)             NOT NULL,
    updated_at          TIMESTAMP(6)             NOT NULL,
    binding_id          VARCHAR(64) COLLATE "C"  NOT NULL,
    kind                VARCHAR(32) COLLATE "C"  NOT NULL,
    request_key         VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest      VARCHAR(64) COLLATE "C"  NOT NULL,
    caller_service_id   VARCHAR(64) COLLATE "C"  NOT NULL,
    binding_revision_id VARCHAR(64) COLLATE "C"  NOT NULL,
    revision            INT                      NOT NULL,
    state               VARCHAR(32) COLLATE "C"  NOT NULL,
    applied_version     BIGINT                   NOT NULL,
    applied_at          TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_payment_channel_binding_change_receipt_kind
        CHECK ((kind = 'PUBLISH' AND state = 'ACTIVE') OR (kind = 'SUSPEND' AND state = 'SUSPENDED')
        OR (kind = 'REVOKE' AND state = 'REVOKED')),
    CONSTRAINT ck_payment_channel_binding_change_receipt_revision CHECK (revision > 0 AND applied_version > 0)
);

CREATE UNIQUE INDEX uk_payment_channel_binding_change_receipt_request
    ON payment_channel_binding_change_receipt (binding_id, request_key);

CREATE TABLE payment_attempt
(
    id                        VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_attempt PRIMARY KEY,
    created_at                TIMESTAMP(6)             NOT NULL,
    updated_at                TIMESTAMP(6)             NOT NULL,
    payment_id                VARCHAR(64) COLLATE "C"  NOT NULL,
    attempt_no                INT                      NOT NULL,
    amount_minor              BIGINT                   NOT NULL,
    currency                  VARCHAR(3) COLLATE "C"   NOT NULL,
    binding_revision_id       VARCHAR(64) COLLATE "C"  NOT NULL,
    channel                   VARCHAR(32) COLLATE "C"  NOT NULL,
    access_mode               VARCHAR(24) COLLATE "C"  NOT NULL,
    account_scope_hash        VARCHAR(64) COLLATE "C"  NOT NULL,
    method                    VARCHAR(24) COLLATE "C"  NOT NULL,
    channel_request_no        VARCHAR(64) COLLATE "C"  NOT NULL,
    state                     VARCHAR(32) COLLATE "C"  NOT NULL,
    execution_epoch           BIGINT                   NOT NULL DEFAULT 0,
    no_collection_evidence_id VARCHAR(64) COLLATE "C"  NULL,
    limit_operation_id        VARCHAR(64) COLLATE "C"  NOT NULL,
    caller_service_id         VARCHAR(64) COLLATE "C"  NOT NULL,
    request_key               VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest            VARCHAR(64) COLLATE "C"  NOT NULL,
    payment_request_digest    VARCHAR(64) COLLATE "C"  NOT NULL,
    prepared_input_ref        VARCHAR(64) COLLATE "C"  NULL,
    risk_consultation_started BOOLEAN                  NOT NULL DEFAULT FALSE,
    risk_decision             VARCHAR(24) COLLATE "C"  NULL,
    risk_reason               VARCHAR(64) COLLATE "C"  NULL,
    risk_consultation_ref     VARCHAR(128) COLLATE "C" NULL,
    execution_permit_hash     VARCHAR(64) COLLATE "C"  NULL,
    prepared_at               TIMESTAMP(6)             NOT NULL,
    submission_started_at     TIMESTAMP(6)             NULL,
    row_version               BIGINT                   NOT NULL DEFAULT 0,
    CONSTRAINT ck_payment_attempt_attempt_no
        CHECK (attempt_no > 0 AND amount_minor > 0 AND currency = 'CNY' AND row_version >= 0),
    CONSTRAINT ck_payment_attempt_method CHECK (method IN ('PAYMENT_CODE', 'JSAPI', 'H5', 'QR_CODE')),
    CONSTRAINT ck_payment_attempt_state
        CHECK (state IN ('INIT', 'SUBMITTING', 'PENDING', 'UNKNOWN', 'SUCCEEDED', 'FAILED', 'CLOSED')),
    CONSTRAINT ck_payment_attempt_execution_epoch
        CHECK ((execution_epoch = 0 AND execution_permit_hash IS NULL AND submission_started_at IS NULL AND
            state IN ('INIT', 'CLOSED'))
        OR (execution_epoch > 0 AND execution_permit_hash IS NOT NULL AND submission_started_at IS NOT NULL
            AND submission_started_at >= prepared_at AND risk_decision IN ('DEFAULT_ALLOW', 'ALLOW') AND
            risk_reason IS NOT NULL)),
    CONSTRAINT ck_payment_attempt_risk_decision CHECK (risk_decision IS NULL OR risk_consultation_started),
    CONSTRAINT ck_payment_attempt_initial_risk CHECK (state <> 'INIT' OR
           ((risk_consultation_started AND row_version > 0)
            OR (NOT risk_consultation_started AND row_version = 0))),
    CONSTRAINT ck_payment_attempt_no_collection_evidence
        CHECK (state NOT IN ('FAILED', 'CLOSED') OR no_collection_evidence_id IS NOT NULL),
    CONSTRAINT ck_payment_attempt_closed_version CHECK (state <> 'CLOSED' OR row_version > 0),
    CONSTRAINT ck_payment_attempt_risk_fields
        CHECK ((risk_decision IS NULL AND risk_reason IS NULL AND risk_consultation_ref IS NULL)
        OR (risk_decision IN ('DEFAULT_ALLOW', 'ALLOW', 'DENY') AND risk_reason IS NOT NULL))
);

CREATE UNIQUE INDEX uk_payment_attempt_no ON payment_attempt (payment_id, attempt_no);

CREATE UNIQUE INDEX uk_payment_attempt_request ON payment_attempt (payment_id, request_key);

CREATE UNIQUE INDEX uk_payment_attempt_channel_request
    ON payment_attempt (channel, account_scope_hash, channel_request_no);

CREATE INDEX ix_payment_attempt_recovery ON payment_attempt (state, updated_at, id);

CREATE TABLE payment_routing_profile
(
    id                VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_routing_profile PRIMARY KEY,
    created_at        TIMESTAMP(6)             NOT NULL,
    updated_at        TIMESTAMP(6)             NOT NULL,
    profile_ref       VARCHAR(128) COLLATE "C" NOT NULL,
    payee_merchant_id VARCHAR(64) COLLATE "C"  NOT NULL,
    spec_payload      TEXT                     NOT NULL,
    content_hash      VARCHAR(64) COLLATE "C"  NOT NULL,
    caller_service_id VARCHAR(64) COLLATE "C"  NOT NULL,
    request_key       VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest    VARCHAR(64) COLLATE "C"  NOT NULL,
    published_at      TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_payment_routing_profile_spec_payload CHECK (spec_payload:: json IS NOT NULL),
    CONSTRAINT ck_payment_routing_profile_spec_size CHECK (CHAR_LENGTH(spec_payload) <= 65536)
);

CREATE UNIQUE INDEX uk_payment_routing_profile_ref ON payment_routing_profile (profile_ref);

CREATE UNIQUE INDEX uk_payment_routing_profile_request ON payment_routing_profile (caller_service_id, request_key);

CREATE INDEX ix_payment_routing_profile_payee
    ON payment_routing_profile (payee_merchant_id, published_at, id);

CREATE TABLE payment_channel_receipt
(
    id                  VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_channel_receipt PRIMARY KEY,
    created_at          TIMESTAMP(6)             NOT NULL,
    updated_at          TIMESTAMP(6)             NOT NULL,
    payment_id          VARCHAR(64) COLLATE "C"  NOT NULL,
    attempt_id          VARCHAR(64) COLLATE "C"  NOT NULL,
    channel             VARCHAR(32) COLLATE "C"  NOT NULL,
    binding_revision_id VARCHAR(64) COLLATE "C"  NOT NULL,
    account_scope_hash  VARCHAR(64) COLLATE "C"  NOT NULL,
    channel_request_no  VARCHAR(64) COLLATE "C"  NOT NULL,
    source              VARCHAR(32) COLLATE "C"  NOT NULL,
    receipt_key         VARCHAR(128) COLLATE "C" NOT NULL,
    facts_digest        VARCHAR(64) COLLATE "C"  NOT NULL,
    source_digest       VARCHAR(64) COLLATE "C"  NOT NULL,
    observation_payload TEXT                     NOT NULL,
    disposition         VARCHAR(24) COLLATE "C"  NOT NULL,
    reason_code         VARCHAR(64) COLLATE "C"  NULL,
    received_at         TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_payment_channel_receipt_source
        CHECK (source IN ('SUBMIT_RESPONSE', 'QUERY_RESPONSE', 'CLOSE_RESPONSE', 'CALLBACK')),
    CONSTRAINT ck_payment_channel_receipt_disposition CHECK (disposition IN ('APPLIED', 'IGNORED', 'CONFLICT')),
    CONSTRAINT ck_payment_channel_receipt_conflict_reason CHECK (disposition <> 'CONFLICT' OR reason_code IS NOT NULL),
    CONSTRAINT ck_payment_channel_receipt_observation_payload
        CHECK (observation_payload:: json IS NOT NULL AND CHAR_LENGTH(observation_payload) <= 32768)
);

CREATE UNIQUE INDEX uk_payment_channel_receipt_source_key ON payment_channel_receipt (attempt_id, source, receipt_key);

CREATE INDEX ix_payment_channel_receipt_payment_id ON payment_channel_receipt (payment_id, received_at, id);

CREATE TABLE payment_result_anomaly
(
    id                  VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_payment_result_anomaly PRIMARY KEY,
    created_at          TIMESTAMP(6)            NOT NULL,
    updated_at          TIMESTAMP(6)            NOT NULL,
    payment_id          VARCHAR(64) COLLATE "C" NOT NULL,
    attempt_id          VARCHAR(64) COLLATE "C" NOT NULL,
    receipt_id          VARCHAR(64) COLLATE "C" NOT NULL,
    reason_code         VARCHAR(64) COLLATE "C" NOT NULL,
    facts_digest        VARCHAR(64) COLLATE "C" NOT NULL,
    observation_payload TEXT                    NOT NULL,
    received_at         TIMESTAMP(6)            NOT NULL,
    CONSTRAINT ck_payment_result_anomaly_observation_payload
        CHECK (observation_payload:: json IS NOT NULL AND CHAR_LENGTH(observation_payload) <= 32768)
);

CREATE UNIQUE INDEX uk_payment_result_anomaly_receipt_facts_reason
    ON payment_result_anomaly (receipt_id, facts_digest, reason_code);

CREATE INDEX ix_payment_result_anomaly_payment ON payment_result_anomaly (payment_id, received_at, id);

CREATE TABLE payment_channel_transaction_claim
(
    id                     VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_channel_transaction_claim PRIMARY KEY,
    created_at             TIMESTAMP(6)             NOT NULL,
    updated_at             TIMESTAMP(6)             NOT NULL,
    payment_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    attempt_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    channel                VARCHAR(32) COLLATE "C"  NOT NULL,
    binding_revision_id    VARCHAR(64) COLLATE "C"  NOT NULL,
    account_scope_hash     VARCHAR(64) COLLATE "C"  NOT NULL,
    channel_request_no     VARCHAR(64) COLLATE "C"  NOT NULL,
    amount_minor           BIGINT                   NOT NULL,
    currency               VARCHAR(3) COLLATE "C"   NOT NULL,
    channel_transaction_no VARCHAR(128) COLLATE "C" NOT NULL,
    succeeded_at           TIMESTAMP(6)             NOT NULL,
    receipt_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    CONSTRAINT ck_payment_channel_transaction_claim_amount_minor CHECK (amount_minor > 0 AND currency = 'CNY')
);

CREATE UNIQUE INDEX uk_payment_channel_transaction_claim_channel
    ON payment_channel_transaction_claim (channel, account_scope_hash, channel_transaction_no);

CREATE UNIQUE INDEX uk_payment_channel_transaction_claim_attempt ON payment_channel_transaction_claim (attempt_id);

CREATE UNIQUE INDEX uk_payment_channel_transaction_claim_payment ON payment_channel_transaction_claim (payment_id);

CREATE TABLE payment_refund_order
(
    id                              VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_refund_order PRIMARY KEY,
    created_at                      TIMESTAMP(6)             NOT NULL,
    updated_at                      TIMESTAMP(6)             NOT NULL,
    refund_request_id               VARCHAR(64) COLLATE "C"  NOT NULL,
    allocation_id                   VARCHAR(64) COLLATE "C"  NOT NULL,
    order_id                        VARCHAR(64) COLLATE "C"  NOT NULL,
    payee_merchant_id               VARCHAR(64) COLLATE "C"  NOT NULL,
    store_id VARCHAR(64) COLLATE "C",
    store_code VARCHAR(64) COLLATE "C",
    store_name VARCHAR(128) COLLATE "C",
    merchant_code VARCHAR(64) COLLATE "C",
    merchant_name VARCHAR(200) COLLATE "C",
    routing_profile_ref VARCHAR(128) COLLATE "C",
    original_amount_minor           BIGINT                   NOT NULL,
    payment_id                      VARCHAR(64) COLLATE "C"  NOT NULL,
    original_attempt_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    binding_revision_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    channel                         VARCHAR(32) COLLATE "C"  NOT NULL,
    account_scope_hash              VARCHAR(64) COLLATE "C"  NOT NULL,
    original_channel_request_no     VARCHAR(64) COLLATE "C"  NOT NULL,
    original_channel_transaction_no VARCHAR(128) COLLATE "C" NOT NULL,
    original_succeeded_at           TIMESTAMP(6)             NOT NULL,
    submission_started_at           TIMESTAMP(6)             NULL,
    channel_refund_no               VARCHAR(64) COLLATE "C"  NOT NULL,
    channel_refund_transaction_no   VARCHAR(128) COLLATE "C" NULL,
    amount_minor                    BIGINT                   NOT NULL,
    currency                        VARCHAR(3) COLLATE "C"   NOT NULL,
    state                           VARCHAR(32) COLLATE "C"  NOT NULL,
    first_unknown_at                TIMESTAMP(6)             NULL,
    terminal_evidence_id            VARCHAR(64) COLLATE "C"  NULL,
    next_query_at                   TIMESTAMP(6)             NULL,
    query_sequence                  BIGINT                   NOT NULL DEFAULT 0,
    succeeded_at                    TIMESTAMP(6)             NULL,
    row_version                     BIGINT                   NOT NULL DEFAULT 0,
    CONSTRAINT ck_payment_refund_order_amount_minor
        CHECK (amount_minor > 0 AND amount_minor <= original_amount_minor AND currency = 'CNY' AND row_version >= 0 AND query_sequence >= 0),
    CONSTRAINT ck_payment_refund_order_state CHECK (state IN ('INIT', 'PROCESSING', 'UNKNOWN', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_payment_refund_order_unknown_time CHECK (state <> 'UNKNOWN' OR first_unknown_at IS NOT NULL),
    CONSTRAINT ck_payment_refund_order_submission CHECK ((state = 'INIT' AND submission_started_at IS NULL) OR
           (state <> 'INIT' AND submission_started_at IS NOT NULL)),
    CONSTRAINT ck_payment_refund_order_terminal_evidence
        CHECK ((state IN ('SUCCEEDED', 'FAILED') AND terminal_evidence_id IS NOT NULL)
        OR (state IN ('INIT', 'PROCESSING', 'UNKNOWN') AND terminal_evidence_id IS NULL AND succeeded_at IS NULL)),
    CONSTRAINT ck_payment_refund_order_success_fact
        CHECK (state <> 'SUCCEEDED' OR (succeeded_at IS NOT NULL AND channel_refund_transaction_no IS NOT NULL))
);

CREATE INDEX ix_payment_refund_order_store
    ON payment_refund_order (payee_merchant_id, store_id, created_at);

CREATE UNIQUE INDEX uk_payment_refund_order_channel_refund_allocation ON payment_refund_order (allocation_id);

CREATE UNIQUE INDEX uk_payment_refund_order_channel_no
    ON payment_refund_order (channel, account_scope_hash, channel_refund_no);

CREATE INDEX ix_payment_refund_order_child_request ON payment_refund_order (refund_request_id, id);

CREATE INDEX ix_payment_refund_order_query ON payment_refund_order (state, next_query_at, id);

CREATE INDEX ix_payment_refund_order_callback_lookup
    ON payment_refund_order (binding_revision_id, channel_refund_no);

CREATE TABLE payment_refund_channel_receipt
(
    id                  VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_refund_channel_receipt PRIMARY KEY,
    created_at          TIMESTAMP(6)             NOT NULL,
    updated_at          TIMESTAMP(6)             NOT NULL,
    refund_id           VARCHAR(64) COLLATE "C"  NOT NULL,
    source              VARCHAR(32) COLLATE "C"  NOT NULL,
    receipt_key         VARCHAR(128) COLLATE "C" NOT NULL,
    facts_digest        VARCHAR(64) COLLATE "C"  NOT NULL,
    source_digest       VARCHAR(64) COLLATE "C"  NOT NULL,
    observation_payload TEXT                     NOT NULL,
    disposition         VARCHAR(24) COLLATE "C"  NOT NULL,
    reason_code         VARCHAR(64) COLLATE "C"  NULL,
    received_at         TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_payment_refund_channel_receipt_source CHECK (source IN ('SUBMIT_RESPONSE', 'QUERY_RESPONSE', 'CALLBACK')),
    CONSTRAINT ck_payment_refund_channel_receipt_observation_payload
        CHECK (observation_payload:: json IS NOT NULL AND OCTET_LENGTH(observation_payload) <= 32768),
    CONSTRAINT ck_payment_refund_channel_receipt_disposition CHECK (disposition IN ('APPLIED', 'IGNORED', 'CONFLICT')),
    CONSTRAINT ck_payment_refund_channel_receipt_conflict_reason CHECK (disposition <> 'CONFLICT' OR reason_code IS NOT NULL)
);

CREATE UNIQUE INDEX uk_payment_refund_channel_receipt_source_key
    ON payment_refund_channel_receipt (refund_id, source, receipt_key);

CREATE TABLE payment_refund_result_anomaly
(
    id                  VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_payment_refund_result_anomaly PRIMARY KEY,
    created_at          TIMESTAMP(6)            NOT NULL,
    updated_at          TIMESTAMP(6)            NOT NULL,
    refund_id           VARCHAR(64) COLLATE "C" NOT NULL,
    receipt_id          VARCHAR(64) COLLATE "C" NOT NULL,
    reason_code         VARCHAR(64) COLLATE "C" NOT NULL,
    facts_digest        VARCHAR(64) COLLATE "C" NOT NULL,
    observation_payload TEXT                    NOT NULL,
    received_at         TIMESTAMP(6)            NOT NULL,
    CONSTRAINT ck_payment_refund_result_anomaly_observation_payload
        CHECK (observation_payload:: json IS NOT NULL AND OCTET_LENGTH(observation_payload) <= 32768)
);

CREATE UNIQUE INDEX uk_payment_refund_result_anomaly_receipt_facts_reason
    ON payment_refund_result_anomaly (receipt_id, facts_digest, reason_code);

CREATE INDEX ix_payment_refund_result_anomaly_refund_id ON payment_refund_result_anomaly (refund_id, received_at, id);

CREATE TABLE payment_refund_transaction_claim
(
    id                              VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_refund_transaction_claim PRIMARY KEY,
    created_at                      TIMESTAMP(6)             NOT NULL,
    updated_at                      TIMESTAMP(6)             NOT NULL,
    refund_id                       VARCHAR(64) COLLATE "C"  NOT NULL,
    payment_id                      VARCHAR(64) COLLATE "C"  NOT NULL,
    attempt_id                      VARCHAR(64) COLLATE "C"  NOT NULL,
    channel                         VARCHAR(32) COLLATE "C"  NOT NULL,
    binding_revision_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    account_scope_hash              VARCHAR(64) COLLATE "C"  NOT NULL,
    channel_request_no              VARCHAR(64) COLLATE "C"  NOT NULL,
    original_channel_transaction_no VARCHAR(128) COLLATE "C" NOT NULL,
    channel_refund_no               VARCHAR(64) COLLATE "C"  NOT NULL,
    amount_minor                    BIGINT                   NOT NULL,
    currency                        VARCHAR(3) COLLATE "C"   NOT NULL,
    channel_refund_transaction_no   VARCHAR(128) COLLATE "C" NOT NULL,
    succeeded_at                    TIMESTAMP(6)             NOT NULL,
    receipt_id                      VARCHAR(64) COLLATE "C"  NOT NULL,
    CONSTRAINT ck_payment_refund_transaction_claim_amount_minor CHECK (amount_minor > 0 AND currency = 'CNY')
);

CREATE UNIQUE INDEX uk_payment_refund_transaction_claim_channel
    ON payment_refund_transaction_claim (channel, account_scope_hash, channel_refund_transaction_no);

CREATE UNIQUE INDEX uk_payment_refund_transaction_claim_child ON payment_refund_transaction_claim (refund_id);

CREATE TABLE payment_refund_recovery_cursor
(
    id         VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_payment_refund_recovery_cursor PRIMARY KEY,
    created_at TIMESTAMP(6)            NOT NULL,
    updated_at TIMESTAMP(6)            NOT NULL,
    generation BIGINT                  NOT NULL,
    due_at     TIMESTAMP(6)            NOT NULL,
    completed  BOOLEAN                 NOT NULL DEFAULT FALSE,
    CONSTRAINT ck_payment_refund_recovery_cursor_generation CHECK (generation >= 0)
);


CREATE TABLE payment_action
(
    id                  VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_payment_action PRIMARY KEY,
    created_at          TIMESTAMP(6)            NOT NULL,
    updated_at          TIMESTAMP(6)            NOT NULL,
    payment_id          VARCHAR(64) COLLATE "C" NOT NULL,
    channel             VARCHAR(32) COLLATE "C" NOT NULL,
    binding_revision_id VARCHAR(64) COLLATE "C" NOT NULL,
    account_scope_hash  VARCHAR(64) COLLATE "C" NOT NULL,
    channel_request_no  VARCHAR(64) COLLATE "C" NOT NULL,
    amount_minor        BIGINT                  NOT NULL,
    currency            VARCHAR(3) COLLATE "C"  NOT NULL,
    execution_epoch     BIGINT                  NOT NULL,
    source              VARCHAR(32) COLLATE "C" NOT NULL,
    receipt_id          VARCHAR(64) COLLATE "C" NULL,
    source_digest       VARCHAR(64) COLLATE "C" NOT NULL,
    issued_at           TIMESTAMP(6)            NOT NULL,
    expires_at          TIMESTAMP(6)            NOT NULL,
    action_kind         VARCHAR(32) COLLATE "C" NOT NULL,
    action_payload      TEXT                    NOT NULL,
    payload_hash        VARCHAR(64) COLLATE "C" NOT NULL,
    CONSTRAINT ck_payment_action_source
        CHECK ((source = 'CHANNEL_RECEIPT' AND receipt_id IS NOT NULL AND action_kind NOT IN ('ALIPAY_H5', 'UNIONPAY_H5'))
        OR (source = 'LOCAL_SIGNED' AND receipt_id IS NULL AND action_kind IN ('ALIPAY_H5', 'UNIONPAY_H5') AND
            source_digest = payload_hash)),
    CONSTRAINT ck_payment_action_amount_minor CHECK (amount_minor > 0 AND execution_epoch > 0 AND currency = 'CNY')
);

CREATE INDEX ix_payment_action_owner ON payment_action (payment_id);

CREATE UNIQUE INDEX uk_payment_action_receipt ON payment_action (receipt_id);

CREATE TABLE payment_recovery_cursor
(
    id         VARCHAR(64) COLLATE "C" NOT NULL
        CONSTRAINT pk_payment_recovery_cursor PRIMARY KEY,
    created_at TIMESTAMP(6)            NOT NULL,
    updated_at TIMESTAMP(6)            NOT NULL,
    generation BIGINT                  NOT NULL,
    due_at     TIMESTAMP(6)            NOT NULL,
    completed  BOOLEAN                 NOT NULL DEFAULT FALSE,
    CONSTRAINT ck_payment_recovery_cursor_generation CHECK (generation >= 0)
);


CREATE TABLE payment_recovery_retry_receipt
(
    id                       VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_recovery_retry_receipt PRIMARY KEY,
    created_at               TIMESTAMP(6)             NOT NULL,
    updated_at               TIMESTAMP(6)             NOT NULL,
    request_key              VARCHAR(128) COLLATE "C" NOT NULL,
    caller_scope_hash        VARCHAR(64) COLLATE "C"  NOT NULL,
    caller_service_id        VARCHAR(64) COLLATE "C"  NOT NULL,
    operator_id              VARCHAR(64)  NULL,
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
    CONSTRAINT ck_payment_recovery_retry_receipt_generation CHECK (generation >= 0 AND expected_attempts > 0),
    CONSTRAINT ck_payment_recovery_retry_receipt_kind
        CHECK (kind IN ('COLLECTION', 'REFUND_CHILD', 'FINANCIAL_DELIVERY', 'PROJECTION_DELIVERY')),
    CONSTRAINT ck_payment_recovery_retry_receipt_result CHECK (result IN ('RETRIED', 'NO_LONGER_NEEDED'))
);

CREATE UNIQUE INDEX uk_payment_recovery_retry_receipt_caller_scope_hash
    ON payment_recovery_retry_receipt (caller_scope_hash, request_key);

CREATE INDEX ix_payment_recovery_retry_receipt_order ON payment_recovery_retry_receipt (order_id, accepted_at);

CREATE TABLE payment_refund_acceptance_evidence
(
    id                              VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_refund_acceptance_evidence PRIMARY KEY,
    created_at                      TIMESTAMP(6)             NOT NULL,
    updated_at                      TIMESTAMP(6)             NOT NULL,
    payment_id                      VARCHAR(64) COLLATE "C"  NOT NULL,
    attempt_id                      VARCHAR(64) COLLATE "C"  NOT NULL,
    channel                         VARCHAR(32) COLLATE "C"  NOT NULL,
    binding_revision_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    account_scope_hash              VARCHAR(64) COLLATE "C"  NOT NULL,
    channel_request_no              VARCHAR(64) COLLATE "C"  NOT NULL,
    original_channel_transaction_no VARCHAR(128) COLLATE "C" NOT NULL,
    channel_refund_no               VARCHAR(64) COLLATE "C"  NOT NULL,
    amount_minor                    BIGINT                   NOT NULL,
    currency                        VARCHAR(3) COLLATE "C"   NOT NULL,
    accepted_at                     TIMESTAMP(6)             NOT NULL,
    receipt_id                      VARCHAR(64) COLLATE "C"  NOT NULL,
    CONSTRAINT ck_payment_refund_acceptance_evidence_amount_minor CHECK (amount_minor > 0 AND currency = 'CNY')
);

CREATE TABLE payment_reconciliation_capture
(
    id                   VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_reconciliation_capture PRIMARY KEY,
    created_at           TIMESTAMP(6)             NOT NULL,
    updated_at           TIMESTAMP(6)             NOT NULL,
    caller_service_id    VARCHAR(64) COLLATE "C"  NOT NULL,
    request_key          VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest       VARCHAR(64) COLLATE "C"  NOT NULL,
    channel              VARCHAR(32) COLLATE "C"  NOT NULL,
    account_scope_hash   VARCHAR(64) COLLATE "C"  NOT NULL,
    bill_date            DATE                     NOT NULL,
    statement_profile    VARCHAR(64) COLLATE "C"  NOT NULL,
    system_zone          VARCHAR(64) COLLATE "C"  NOT NULL,
    state                VARCHAR(32) COLLATE "C"  NOT NULL,
    started_at           TIMESTAMP(6)             NULL,
    finished_at          TIMESTAMP(6)             NULL,
    payment_count        BIGINT                   NULL,
    payment_amount_minor BIGINT                   NULL,
    refund_count         BIGINT                   NULL,
    refund_amount_minor  BIGINT                   NULL,
    content_hash         VARCHAR(64) COLLATE "C"  NULL,
    blocker              VARCHAR(64) COLLATE "C"  NULL,
    blocker_subject_id   VARCHAR(64) COLLATE "C"  NULL,
    row_version          BIGINT                   NOT NULL,
    CONSTRAINT ck_payment_reconciliation_capture_channel
        CHECK (channel = 'WECHAT' AND statement_profile = 'wechat-trade-all-20260116' AND
           row_version = CASE WHEN state = 'INIT' THEN 0 ELSE 1 END),
    CONSTRAINT ck_payment_reconciliation_capture_state CHECK ((state = 'INIT' AND started_at IS NULL AND finished_at IS NULL)
        OR (state IN ('SEALED', 'BLOCKED') AND started_at IS NOT NULL AND finished_at IS NOT NULL AND
            finished_at >= started_at)),
    CONSTRAINT ck_payment_reconciliation_capture_sealed_totals
        CHECK ((state = 'SEALED' AND payment_count IS NOT NULL AND payment_amount_minor IS NOT NULL AND
            refund_count IS NOT NULL
        AND refund_amount_minor IS NOT NULL AND content_hash IS NOT NULL AND payment_count >= 0 AND refund_count >= 0
        AND payment_amount_minor >= payment_count AND refund_amount_minor >= refund_count
        AND ((payment_count = 0 AND payment_amount_minor = 0) OR (payment_count > 0 AND payment_amount_minor > 0))
        AND ((refund_count = 0 AND refund_amount_minor = 0) OR (refund_count > 0 AND refund_amount_minor > 0)))
        OR (state IN ('INIT', 'BLOCKED') AND payment_count IS NULL AND payment_amount_minor IS NULL AND
            refund_count IS NULL AND refund_amount_minor IS NULL AND content_hash IS NULL)),
    CONSTRAINT ck_payment_reconciliation_capture_blocker
        CHECK ((state = 'BLOCKED' AND blocker IS NOT NULL AND blocker_subject_id IS NOT NULL)
        OR (state IN ('INIT', 'SEALED') AND blocker IS NULL AND blocker_subject_id IS NULL))
);

CREATE UNIQUE INDEX uk_payment_reconciliation_capture_request
    ON payment_reconciliation_capture (caller_service_id, request_key);

CREATE TABLE payment_reconciliation_line
(
    id                     VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_reconciliation_line PRIMARY KEY,
    created_at             TIMESTAMP(6)             NOT NULL,
    updated_at             TIMESTAMP(6)             NOT NULL,
    capture_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    ordinal                BIGINT                   NOT NULL,
    key_hash               VARCHAR(64) COLLATE "C"  NOT NULL,
    kind                   VARCHAR(32) COLLATE "C"  NOT NULL,
    channel_transaction_no VARCHAR(128) COLLATE "C" NOT NULL,
    channel_refund_no      VARCHAR(64) COLLATE "C"  NULL,
    merchant_payment_no    VARCHAR(64) COLLATE "C"  NOT NULL,
    amount_minor           BIGINT                   NOT NULL,
    currency               VARCHAR(3) COLLATE "C"   NOT NULL,
    status                 VARCHAR(32) COLLATE "C"  NOT NULL,
    source_at              TIMESTAMP(6)             NOT NULL,
    source_id              VARCHAR(64) COLLATE "C"  NOT NULL,
    evidence_id            VARCHAR(64) COLLATE "C"  NOT NULL,
    source_version         BIGINT                   NOT NULL,
    CONSTRAINT ck_payment_reconciliation_line_ordinal
        CHECK (ordinal > 0 AND amount_minor > 0 AND currency = 'CNY' AND source_version >= 0),
    CONSTRAINT ck_payment_reconciliation_line_kind
        CHECK ((kind = 'PAYMENT' AND channel_refund_no IS NULL AND status = 'SUCCEEDED')
        OR (kind = 'REFUND' AND channel_refund_no IS NOT NULL AND
            status IN ('PROCESSING', 'SUCCEEDED', 'FAILED', 'UNKNOWN')))
);

CREATE UNIQUE INDEX uk_payment_reconciliation_line_capture_ordinal ON payment_reconciliation_line (capture_id, ordinal);

CREATE UNIQUE INDEX uk_payment_reconciliation_line_capture_key ON payment_reconciliation_line (capture_id, key_hash);

CREATE TABLE payment_close_evidence
(
    id                     VARCHAR(64) COLLATE "C"  NOT NULL
        CONSTRAINT pk_payment_close_evidence PRIMARY KEY,
    created_at             TIMESTAMP(6)             NOT NULL,
    updated_at             TIMESTAMP(6)             NOT NULL,
    payment_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    attempt_id             VARCHAR(64) COLLATE "C"  NOT NULL,
    channel                VARCHAR(32) COLLATE "C"  NOT NULL,
    binding_revision_id    VARCHAR(64) COLLATE "C"  NOT NULL,
    account_scope_hash     VARCHAR(64) COLLATE "C"  NOT NULL,
    channel_request_no     VARCHAR(64) COLLATE "C"  NOT NULL,
    amount_minor           BIGINT                   NOT NULL,
    currency               VARCHAR(3) COLLATE "C"   NOT NULL,
    channel_transaction_no VARCHAR(128) COLLATE "C",
    receipt_key            VARCHAR(128) COLLATE "C" NOT NULL,
    source_digest          VARCHAR(64) COLLATE "C"  NOT NULL,
    execution_epoch        BIGINT                   NOT NULL,
    recorded_at            TIMESTAMP(6)             NOT NULL,
    CONSTRAINT ck_payment_close_evidence_id
        CHECK (id = attempt_id AND amount_minor > 0 AND currency = 'CNY' AND execution_epoch > 0)
);

CREATE INDEX ix_payment_attempt_callback_request
    ON payment_attempt (binding_revision_id, channel_request_no);

CREATE INDEX ix_payment_refund_acceptance_evidence_window
    ON payment_refund_acceptance_evidence (channel, account_scope_hash, accepted_at, id);

CREATE INDEX ix_payment_refund_order_recon_lookup ON payment_refund_order (channel, account_scope_hash,
                                                           original_channel_request_no, channel_refund_no);

-- UnknownRecoveryReaderImpl pages in time/ID order across both collection states.
CREATE INDEX ix_payment_order_unknown_window ON payment_order (first_unknown_at, id)
    WHERE state IN ('UNKNOWN', 'CLOSING');

CREATE INDEX ix_payment_refund_order_unknown_window ON payment_refund_order (first_unknown_at, id)
    WHERE state = 'UNKNOWN';

-- PaymentCaptureReaderImpl scans an account window and finds the earliest unresolved submission.
CREATE INDEX ix_payment_channel_transaction_claim_window
    ON payment_channel_transaction_claim (channel, account_scope_hash, succeeded_at, id);

CREATE INDEX ix_payment_attempt_unresolved_window
    ON payment_attempt (channel, account_scope_hash, submission_started_at, id)
    WHERE submission_started_at IS NOT NULL AND no_collection_evidence_id IS NULL;

CREATE INDEX ix_payment_refund_order_submitted_window
    ON payment_refund_order (channel, account_scope_hash, submission_started_at, id)
    WHERE submission_started_at IS NOT NULL;

CREATE INDEX ix_payment_failed_recovery_task ON loadup_task (task_type, status, id);
