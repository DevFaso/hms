-- V530: blind indexes for patient identifiers (groundwork; nothing reads them yet).
--
-- 1. clinical.patients gains one keyed, one-way index entry per identifier that is looked up
--    (e-mail address, both phone numbers as the whole number and as its national digits, the family
--    name as the duplicate check blocks on it, the whole name) and the id of the index key the row's
--    entries were made under. The application writes them on every insert and update once an index key is configured,
--    and a rebuild run fills the rows written before. All NULL until then.
-- 2. clinical.patient_search_tokens holds the name search tokens of each patient: one per word of the
--    name and one per start of a word (3 to 10 characters).
-- 3. The identifier columns of clinical.patients become TEXT, so that they can hold an encrypted value
--    later (as V55 did for the address and the clinical narratives). The entity keeps enforcing the
--    length of what a user may type. varchar to text rewrites no row.
--
-- Additive and idempotent. No data is changed: SQL holds no key, so it can make no entry.
--
-- The index on email_bidx is deliberately NOT unique: the database has never held a patient's e-mail
-- address unique (relatives share one), and an index entry must not be stricter than its column.
--
-- Rollback: revert the code; the columns and the table are then ignored. A build without this code
-- changes a patient's identifiers without touching the row's entries. Nothing needs to be reset for
-- that. When the code is back, the rebuild run makes each row's entries again from its values, finds
-- the rows whose entries no longer match (name_bidx stands for the name search tokens) and indexes
-- them again. A later migration may drop the columns, and this file is never edited once applied.

ALTER TABLE clinical.patients ADD COLUMN IF NOT EXISTS email_bidx                 VARCHAR(76);
ALTER TABLE clinical.patients ADD COLUMN IF NOT EXISTS phone_primary_e164_bidx    VARCHAR(76);
ALTER TABLE clinical.patients ADD COLUMN IF NOT EXISTS phone_primary_sub8_bidx    VARCHAR(76);
ALTER TABLE clinical.patients ADD COLUMN IF NOT EXISTS phone_secondary_e164_bidx  VARCHAR(76);
ALTER TABLE clinical.patients ADD COLUMN IF NOT EXISTS phone_secondary_sub8_bidx  VARCHAR(76);
ALTER TABLE clinical.patients ADD COLUMN IF NOT EXISTS family_key_bidx            VARCHAR(76);
ALTER TABLE clinical.patients ADD COLUMN IF NOT EXISTS name_bidx                  VARCHAR(76);
ALTER TABLE clinical.patients ADD COLUMN IF NOT EXISTS search_index_key_id        VARCHAR(32);

CREATE INDEX IF NOT EXISTS idx_patient_email_bidx
    ON clinical.patients (email_bidx) WHERE email_bidx IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_patient_phone_primary_e164_bidx
    ON clinical.patients (phone_primary_e164_bidx) WHERE phone_primary_e164_bidx IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_patient_phone_primary_sub8_bidx
    ON clinical.patients (phone_primary_sub8_bidx) WHERE phone_primary_sub8_bidx IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_patient_phone_secondary_e164_bidx
    ON clinical.patients (phone_secondary_e164_bidx) WHERE phone_secondary_e164_bidx IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_patient_phone_secondary_sub8_bidx
    ON clinical.patients (phone_secondary_sub8_bidx) WHERE phone_secondary_sub8_bidx IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_patient_family_key_bidx
    ON clinical.patients (family_key_bidx) WHERE family_key_bidx IS NOT NULL;

CREATE TABLE IF NOT EXISTS clinical.patient_search_tokens (
    token      VARCHAR(40) NOT NULL,
    patient_id UUID        NOT NULL,
    kind       SMALLINT    NOT NULL,
    key_id     VARCHAR(32) NOT NULL,
    CONSTRAINT pk_patient_search_tokens PRIMARY KEY (token, patient_id, kind),
    CONSTRAINT fk_patient_search_tokens_patient FOREIGN KEY (patient_id)
        REFERENCES clinical.patients (id) ON DELETE CASCADE,
    CONSTRAINT ck_patient_search_tokens_kind CHECK (kind IN (0, 1))
);

CREATE INDEX IF NOT EXISTS idx_patient_search_tokens_patient
    ON clinical.patient_search_tokens (patient_id);

ALTER TABLE clinical.patients ALTER COLUMN first_name             TYPE TEXT;
ALTER TABLE clinical.patients ALTER COLUMN last_name              TYPE TEXT;
ALTER TABLE clinical.patients ALTER COLUMN middle_name            TYPE TEXT;
ALTER TABLE clinical.patients ALTER COLUMN phone_number_primary   TYPE TEXT;
ALTER TABLE clinical.patients ALTER COLUMN phone_number_secondary TYPE TEXT;
ALTER TABLE clinical.patients ALTER COLUMN email                  TYPE TEXT;
ALTER TABLE clinical.patients ALTER COLUMN city                   TYPE TEXT;
ALTER TABLE clinical.patients ALTER COLUMN state                  TYPE TEXT;
ALTER TABLE clinical.patients ALTER COLUMN zip_code               TYPE TEXT;
