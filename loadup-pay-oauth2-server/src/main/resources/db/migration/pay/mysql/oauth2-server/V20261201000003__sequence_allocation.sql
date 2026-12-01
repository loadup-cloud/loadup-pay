-- Sequence storage for the OAuth server audit module.
-- MySQL 8 sequence allocation schema.
CREATE TABLE IF NOT EXISTS loadup_sequence_allocation
(
    id            VARCHAR(64)  NOT NULL,
    created_at    DATETIME(6)  NOT NULL,
    updated_at    DATETIME(6)  NOT NULL,
    deleted       BOOLEAN      NOT NULL DEFAULT FALSE,
    scope_key     VARCHAR(160) NOT NULL,
    max_allocated BIGINT       NOT NULL,
    max_value     BIGINT       NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_loadup_sequence_scope UNIQUE (scope_key),
    CONSTRAINT chk_loadup_sequence_bounds CHECK (max_allocated >= 0 AND max_allocated <= max_value AND max_value > 0),
    CONSTRAINT chk_loadup_sequence_deleted CHECK (NOT deleted)
) ENGINE = InnoDB DEFAULT CHARACTER SET ascii COLLATE ascii_bin;
