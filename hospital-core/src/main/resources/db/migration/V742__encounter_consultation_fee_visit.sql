-- =====================================================================
-- V742: the visit whose invoice carries the consultation fee another
-- visit of the same episode left off (one consultation fee per episode,
-- owner decision 2026-12-12; review of #1775).
--
-- Written when a visit or a stay is billed without its consultation
-- because another visit of the episode has it. While it stands, that
-- other invoice is not cancelled and its consultation line is not
-- removed until this visit bills one: otherwise nobody pays the fee.
--
-- Additive and nullable, guarded with IF NOT EXISTS; no backfill (a fee
-- left off before this release is only in the audit log). Forward-only.
-- =====================================================================
ALTER TABLE clinical.encounters
    ADD COLUMN IF NOT EXISTS consultation_fee_visit_id UUID;

CREATE INDEX IF NOT EXISTS idx_encounter_consultation_fee_visit
    ON clinical.encounters (consultation_fee_visit_id)
    WHERE consultation_fee_visit_id IS NOT NULL;
