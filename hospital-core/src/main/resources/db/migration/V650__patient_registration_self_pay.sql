-- =====================================================================
-- V650 — self-pay declaration on a patient's registration at a hospital
-- (QA r97, R97-01).
--
-- A patient with no insurance by choice was always counted as an
-- "insurance problem / missing insurance" at the front desk, with no way
-- to record that they pay for their own care. The desk now records the
-- declaration on the patient's registration at the hospital: when, and
-- by whom. NULL means not declared (every existing row).
--
-- Strictly additive, nullable, no backfill; guarded with IF NOT EXISTS.
-- Forward-only: no automated rollback is declared.
-- V651–V654 are reserved for the same branch and unused.
-- =====================================================================
ALTER TABLE clinical.patient_hospital_registrations
    ADD COLUMN IF NOT EXISTS self_pay_declared_at TIMESTAMP;

ALTER TABLE clinical.patient_hospital_registrations
    ADD COLUMN IF NOT EXISTS self_pay_declared_by UUID;
