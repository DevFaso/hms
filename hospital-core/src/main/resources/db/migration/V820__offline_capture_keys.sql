-- V820: offline capture of vital signs (phase 1).
--
-- What a device keeps while it waits for the connection is encrypted with a key that belongs to
-- one account and is kept here, never on the device. One row per account, created the first time
-- the account asks; the value is stored encrypted like every other protected column.

CREATE TABLE IF NOT EXISTS security.offline_capture_keys (
    id           UUID         NOT NULL PRIMARY KEY,
    user_id      UUID         NOT NULL,
    key_material TEXT         NOT NULL,
    created_at   TIMESTAMP    NOT NULL,
    updated_at   TIMESTAMP    NOT NULL,
    CONSTRAINT fk_offline_capture_key_user FOREIGN KEY (user_id)
        REFERENCES security.users (id) ON DELETE CASCADE,
    CONSTRAINT uq_offline_capture_key_user UNIQUE (user_id)
);
