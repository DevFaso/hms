ALTER TABLE security.users
    ADD COLUMN login_by_email boolean NOT NULL DEFAULT false,
    ADD COLUMN login_by_phone boolean NOT NULL DEFAULT false,
    ADD COLUMN login_verified_email text,
    ADD COLUMN login_verified_phone text;
