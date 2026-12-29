-- V810: an optional national health code on the patient record (the code a national health system
-- knows the patient by, e.g. the one a referring health post wrote on the referral).
-- The value is stored encrypted by the application; national_health_code_bidx is its keyed, one-way
-- lookup entry (the same blind index as the e-mail address and the phone numbers).
-- Deliberately NOT unique: the format is not settled and a mistyped or shared code must never block a
-- registration or link two records; the application shows the other holder to the desk instead.
-- Additive, idempotent, no backfill.
ALTER TABLE clinical.patients ADD COLUMN IF NOT EXISTS national_health_code TEXT;
ALTER TABLE clinical.patients ADD COLUMN IF NOT EXISTS national_health_code_bidx VARCHAR(76);
CREATE INDEX IF NOT EXISTS idx_patient_national_health_code_bidx
    ON clinical.patients (national_health_code_bidx);
-- The few coded rows the lookup index has not reached yet (none once it is built) are read by id;
-- this keeps that read off a scan of the whole table.
CREATE INDEX IF NOT EXISTS idx_patient_national_health_code_unindexed
    ON clinical.patients (id)
    WHERE national_health_code IS NOT NULL AND national_health_code_bidx IS NULL;
