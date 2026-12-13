-- V532: blind indexes for account identifiers (users and staff).
--
-- 1. security.users gains one keyed, one-way index entry per identifier that is looked up (the e-mail
--    address, the phone number as the whole international number, the whole name) and the id of the
--    index key the row's entries were made under. The application writes them on every insert and
--    update once an index key is configured, and a rebuild run fills the rows written before. All NULL
--    until then.
-- 2. security.user_search_tokens holds the name search tokens of each account: one per word of the
--    first and last name and one per start of a word (3 to 10 characters). Same shape as
--    clinical.patient_search_tokens (V530).
-- 3. The identifier columns of security.users, and the staff record's copy of the name, become TEXT so
--    that they can hold an encrypted value. The entities keep enforcing the length of what a user may
--    type. varchar to text rewrites no row; the existing unique constraints stay as they are.
--
-- Additive and idempotent. No data is changed: SQL holds no key, so it can make no entry.
--
-- The indexes on email_bidx and phone_e164_bidx ARE unique, as uq_user_email and the unique constraint
-- on phone_number are today. An entry is made from the normalised value (the e-mail address trimmed
-- and lower-cased, the phone number as international digits), so two accounts whose addresses differ
-- only by case cannot both be indexed: the rebuild run leaves the second one unindexed and counts it
-- as a conflict to resolve by hand. Every entry is NULL when this runs, so the indexes are created
-- without conflict.
--
-- Rollback: revert the code; the columns and the table are then ignored. When the code is back, the
-- rebuild run makes each row's entries again from its values and indexes again the rows whose entries
-- no longer match. A later migration may drop the columns; this file is never edited once applied.

ALTER TABLE security.users ADD COLUMN IF NOT EXISTS email_bidx          VARCHAR(76);
ALTER TABLE security.users ADD COLUMN IF NOT EXISTS phone_e164_bidx     VARCHAR(76);
ALTER TABLE security.users ADD COLUMN IF NOT EXISTS name_bidx           VARCHAR(76);
ALTER TABLE security.users ADD COLUMN IF NOT EXISTS search_index_key_id VARCHAR(32);

CREATE UNIQUE INDEX IF NOT EXISTS uq_user_email_bidx
    ON security.users (email_bidx) WHERE email_bidx IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uq_user_phone_e164_bidx
    ON security.users (phone_e164_bidx) WHERE phone_e164_bidx IS NOT NULL;

CREATE TABLE IF NOT EXISTS security.user_search_tokens (
    token   VARCHAR(40) NOT NULL,
    user_id UUID        NOT NULL,
    kind    SMALLINT    NOT NULL,
    key_id  VARCHAR(32) NOT NULL,
    CONSTRAINT pk_user_search_tokens PRIMARY KEY (token, user_id, kind),
    CONSTRAINT fk_user_search_tokens_user FOREIGN KEY (user_id)
        REFERENCES security.users (id) ON DELETE CASCADE,
    CONSTRAINT ck_user_search_tokens_kind CHECK (kind IN (0, 1))
);

CREATE INDEX IF NOT EXISTS idx_user_search_tokens_user
    ON security.user_search_tokens (user_id);

ALTER TABLE security.users ALTER COLUMN email        TYPE TEXT;
ALTER TABLE security.users ALTER COLUMN phone_number TYPE TEXT;
ALTER TABLE security.users ALTER COLUMN first_name   TYPE TEXT;
ALTER TABLE security.users ALTER COLUMN last_name    TYPE TEXT;

ALTER TABLE hospital.staff ALTER COLUMN name TYPE TEXT;
