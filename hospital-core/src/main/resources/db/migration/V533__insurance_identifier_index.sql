-- V533: insurance identifiers can be stored encrypted, and the policy number gets a blind index.
--
-- 1. clinical.patient_insurances gains policy_number_bidx: a keyed, one-way index entry of the policy
--    number, in the form <keyId>.<hash>. The application writes it on every insert and update once an
--    index key is configured, and the rebuild run fills the rows written before. NULL until then. The
--    lookups by policy number read it; they are always within one patient (idx_pi_patient), so the
--    entry needs no index of its own.
-- 2. The identifier columns of the coverage row, of the guarantor, of the bordereau line snapshot and
--    of the eligibility check become TEXT, so that they can hold an encrypted value (as V55 did for the
--    clinical narratives, and V530 for the patient). The entities keep enforcing the length of what a
--    user may type. varchar to text rewrites no row. eligibility_checks.payer_response_text is TEXT
--    already.
--
-- Additive and idempotent. No data is changed: SQL holds no key, so it can make no entry and encrypt
-- nothing. No amount, status or settlement column is touched.
--
-- Rollback: revert the code; the new column is then ignored and the wider columns hold what they held.
-- If values were written encrypted meanwhile, keep the code that reads them deployed until they are
-- written back readable. A later migration may drop the column, and this file is never edited once
-- applied.

ALTER TABLE clinical.patient_insurances ADD COLUMN IF NOT EXISTS policy_number_bidx VARCHAR(76);

ALTER TABLE clinical.patient_insurances ALTER COLUMN policy_number   TYPE TEXT;
ALTER TABLE clinical.patient_insurances ALTER COLUMN group_number    TYPE TEXT;
ALTER TABLE clinical.patient_insurances ALTER COLUMN subscriber_name TYPE TEXT;

ALTER TABLE clinical.patient_guarantors ALTER COLUMN full_name TYPE TEXT;
ALTER TABLE clinical.patient_guarantors ALTER COLUMN phone     TYPE TEXT;
ALTER TABLE clinical.patient_guarantors ALTER COLUMN email     TYPE TEXT;
ALTER TABLE clinical.patient_guarantors ALTER COLUMN address   TYPE TEXT;

ALTER TABLE billing.insurer_claim_lines ALTER COLUMN patient_mrn   TYPE TEXT;
ALTER TABLE billing.insurer_claim_lines ALTER COLUMN policy_number TYPE TEXT;

ALTER TABLE clinical.eligibility_checks ALTER COLUMN member_id TYPE TEXT;
