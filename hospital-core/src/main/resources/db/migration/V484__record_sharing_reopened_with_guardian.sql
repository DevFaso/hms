-- V484: a minor's cross-hospital sharing switched back on at the desk with a parent or the legal guardian
-- present (QA D4803, r82; provisional rule MINOR_PORTAL_RIGHTS 2026-11-28.1).
--
-- A 15-17-year-old may close sharing alone; re-opening it needs a parent or the legal guardian. The desk
-- or a hospital admin records, on the opt-out row the re-opening ends, who was present and what was checked:
--   * reopened_guardian_relationship: FATHER, MOTHER or LEGAL_GUARDIAN;
--   * reopened_guardian_document_type / _reference: the document checked (no image). The reference is
--     encrypted by the application;
--   * reopened_minor_co_approved: from 15, the patient was present and agreed (a 15-17-year-old's sharing is not
--     re-opened by the parent alone).
-- Who re-opened it and when are the existing revoked_by_user_id / revoked_at.
--
-- Additive and idempotent. NULL on every existing row. No automated rollback (forward-only).

ALTER TABLE clinical.patient_record_sharing_optouts ADD COLUMN IF NOT EXISTS reopened_guardian_relationship varchar(20);
ALTER TABLE clinical.patient_record_sharing_optouts ADD COLUMN IF NOT EXISTS reopened_guardian_document_type varchar(30);
ALTER TABLE clinical.patient_record_sharing_optouts ADD COLUMN IF NOT EXISTS reopened_guardian_document_reference text;
ALTER TABLE clinical.patient_record_sharing_optouts ADD COLUMN IF NOT EXISTS reopened_minor_co_approved boolean;
