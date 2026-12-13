-- =====================================================================
-- V652 — what was drawn and discarded for a controlled dose
-- (QA r97, R97-28).
--
-- A nurse gave half an ampoule of a controlled drug and the other half
-- was recorded nowhere. The administration now keeps, in the unit the
-- pharmacy handed over, the quantity drawn for the dose and the part of
-- it that was discarded; the dose is the difference. NULL means nothing
-- was stated (every existing row, and every dose of another drug).
--
-- Strictly additive, nullable, no backfill; guarded with IF NOT EXISTS.
-- Forward-only: no automated rollback is declared.
-- =====================================================================
ALTER TABLE clinical.medication_administration_records
    ADD COLUMN IF NOT EXISTS quantity_drawn NUMERIC(12, 2);

ALTER TABLE clinical.medication_administration_records
    ADD COLUMN IF NOT EXISTS waste_quantity NUMERIC(12, 2);
