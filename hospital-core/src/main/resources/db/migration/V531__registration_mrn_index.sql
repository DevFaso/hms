-- V531: a registration's record number (MRN) and registration name can be stored encrypted, and the
-- record number gets a blind index.
--
-- 1. clinical.patient_hospital_registrations gains mrn_bidx: a keyed, one-way index entry of the record
--    number within its hospital, in the form <keyId>.<hash>. The application writes it on every insert
--    and update once an index key is configured, and the rebuild run fills the rows written before.
--    NULL until then.
-- 2. mrn and patient_name become TEXT, so that they can hold an encrypted value (as V530 did for the
--    patient, and V533 for the coverage rows). The entity keeps enforcing the length of what a user may
--    type. varchar to text rewrites no row.
-- 3. Two indexes on the entry:
--    - idx_phr_hospital_mrn_bidx, on (hospital_id, mrn_bidx): what the lookups by record number read.
--    - uk_phr_active_mrn_bidx, unique on (hospital_id, mrn_bidx) for the active rows: the rule of
--      uk_patient_hospital_registration_active_mrn (V101: one active registration per record number
--      and hospital, in any letter case), which means nothing on an encrypted column. Every mrn_bidx
--      is NULL when this runs, so it is created without conflict. V101's index is left in place; a
--      later migration drops it once every number is encrypted.
--
-- Additive and idempotent. No data is changed: SQL holds no key, so it can make no entry and encrypt
-- nothing.
--
-- Rollback: revert the code; the new column and its indexes are then ignored and the wider columns
-- hold what they held. If values were written encrypted meanwhile, keep the code that reads them
-- deployed until they are written back readable. A later migration may drop the column, and this file
-- is never edited once applied.

ALTER TABLE clinical.patient_hospital_registrations ADD COLUMN IF NOT EXISTS mrn_bidx VARCHAR(76);

ALTER TABLE clinical.patient_hospital_registrations ALTER COLUMN mrn          TYPE TEXT;
ALTER TABLE clinical.patient_hospital_registrations ALTER COLUMN patient_name TYPE TEXT;

CREATE INDEX IF NOT EXISTS idx_phr_hospital_mrn_bidx
    ON clinical.patient_hospital_registrations (hospital_id, mrn_bidx)
 WHERE mrn_bidx IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uk_phr_active_mrn_bidx
    ON clinical.patient_hospital_registrations (hospital_id, mrn_bidx)
 WHERE is_active = true
   AND mrn_bidx IS NOT NULL;
