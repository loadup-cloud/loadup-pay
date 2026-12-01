-- Sequence storage for the OAuth server audit module.
-- PostgreSQL sequence allocation schema.
CREATE TABLE IF NOT EXISTS loadup_sequence_allocation
(
    id            VARCHAR(64) COLLATE "C"        NOT NULL,
    created_at    TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    updated_at    TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    deleted       BOOLEAN                        NOT NULL DEFAULT FALSE,
    scope_key     VARCHAR(160) COLLATE "C"        NOT NULL,
    max_allocated BIGINT                         NOT NULL,
    max_value     BIGINT                         NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_loadup_sequence_scope UNIQUE (scope_key),
    CONSTRAINT chk_loadup_sequence_bounds CHECK (max_allocated >= 0 AND max_allocated <= max_value AND max_value > 0),
    CONSTRAINT chk_loadup_sequence_deleted CHECK (NOT deleted)
);
