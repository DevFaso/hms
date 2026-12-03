-- V483: family access to a minor's record given at the desk to a verified parent or legal guardian
-- (QA D4803, r82; provisional rule MINOR_PORTAL_RIGHTS 2026-11-28.1, from the 2026-11-27 research).
--
-- A hospital admin or the desk, after an in-person check, gives a parent or the legal guardian who holds a
-- patient-portal account access to a minor's record. The grant is a clinical.patient_proxies row like any
-- other, stamped as verified (relationship_verified_at / _by, V347), and it records:
--   * guardian_relationship: FATHER, MOTHER or LEGAL_GUARDIAN (relationship keeps PARENT or LEGAL_GUARDIAN);
--   * verification_document_type / _reference: the document checked (no image). The reference is encrypted
--     by the application (an identity document number);
--   * granted_by_staff_user_id / granted_at_hospital_id: who gave it, and where;
--   * revoked_by_user_id / revocation_reason: who withdrew it, and why (encrypted, staff's words).
--
-- One active grant per grantor and holder: a partial unique index, so two desks (or the desk and the portal)
-- giving the same access at once leave one row. Created only when no grantor already holds two active grants
-- for the same holder (every writer checks first, so none should); otherwise a NOTICE is logged and the index
-- is left for an operator to add after the duplicates are resolved (the writers still check first).
--
-- Additive and idempotent. NULL on every existing row (a grant the patient gave themselves, or the
-- mother's grant a recorded birth gives). No automated rollback (forward-only).

ALTER TABLE clinical.patient_proxies ADD COLUMN IF NOT EXISTS guardian_relationship varchar(20);
ALTER TABLE clinical.patient_proxies ADD COLUMN IF NOT EXISTS verification_document_type varchar(30);
ALTER TABLE clinical.patient_proxies ADD COLUMN IF NOT EXISTS verification_document_reference text;
ALTER TABLE clinical.patient_proxies ADD COLUMN IF NOT EXISTS granted_by_staff_user_id uuid;
ALTER TABLE clinical.patient_proxies ADD COLUMN IF NOT EXISTS granted_at_hospital_id uuid;
ALTER TABLE clinical.patient_proxies ADD COLUMN IF NOT EXISTS revoked_by_user_id uuid;
ALTER TABLE clinical.patient_proxies ADD COLUMN IF NOT EXISTS revocation_reason text;
-- The minor a guardian's verification code is sent about: the code gives access to that minor's record only.
ALTER TABLE security.phone_otp_challenges ADD COLUMN IF NOT EXISTS subject_id uuid;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM clinical.patient_proxies
        WHERE status = 'ACTIVE'
        GROUP BY grantor_patient_id, proxy_user_id
        HAVING count(*) > 1
    ) THEN
        CREATE UNIQUE INDEX IF NOT EXISTS uq_patient_proxies_one_active
            ON clinical.patient_proxies (grantor_patient_id, proxy_user_id)
            WHERE status = 'ACTIVE';
    ELSE
        RAISE NOTICE 'V483: duplicate active family-access grants exist; uq_patient_proxies_one_active not created';
    END IF;
END $$;
