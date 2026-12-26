-- =====================================================================
-- V710 — QA r111 P3-01: a deactivated practitioner's future visits are
-- flagged "to reassign", never silently cancelled.
--
-- Deactivating a staff member now closes their free slots and stops their
-- weekly templates. Their future appointments keep their status and are
-- flagged here, so reception works through the list (reassign or cancel).
--
--   needs_reassignment        the visit's practitioner has left
--   reassignment_flagged_at   when the deactivation flagged it
--
-- The partial index serves reception's list (open flags of one hospital).
-- Existing rows default to false: no row changes meaning.
-- Forward-only: no automated rollback is declared.
-- =====================================================================
ALTER TABLE clinical.appointments
    ADD COLUMN IF NOT EXISTS needs_reassignment BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE clinical.appointments
    ADD COLUMN IF NOT EXISTS reassignment_flagged_at TIMESTAMP;

CREATE INDEX IF NOT EXISTS idx_appt_needs_reassignment
    ON clinical.appointments (hospital_id, appointment_date)
    WHERE needs_reassignment;
