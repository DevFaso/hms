CREATE TABLE security.mobile_push_devices (
    installation_id uuid PRIMARY KEY,
    registration_order bigint GENERATED ALWAYS AS IDENTITY,
    user_id uuid NOT NULL REFERENCES security.users(id) ON DELETE CASCADE,
    token_ciphertext text NOT NULL,
    platform varchar(7) NOT NULL CHECK (platform IN ('ANDROID', 'IOS')),
    locale varchar(64),
    app_version varchar(128)
);
CREATE INDEX idx_mobile_push_devices_user ON security.mobile_push_devices (user_id);
