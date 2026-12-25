-- V757 (review of #1834): what a prescription was signed with, kept when its prescriber's staff record is taken up again in
-- another profession. The printed ordonnance reads the licence and the specialization from the staff record; the ones of
-- the former profession are copied onto the prescriptions already signed before the record changes.
--   * prescriber_license_number / prescriber_specialization: as the record had them then (either may be empty).
--   * prescriber_credentials_kept_at: when they were copied; NULL on every other prescription, which reads the record.
-- Additive: nullable columns, no row rewritten. Forward-only, no rollback declared.
ALTER TABLE clinical.prescriptions ADD COLUMN IF NOT EXISTS prescriber_license_number VARCHAR(100);
ALTER TABLE clinical.prescriptions ADD COLUMN IF NOT EXISTS prescriber_specialization VARCHAR(100);
ALTER TABLE clinical.prescriptions ADD COLUMN IF NOT EXISTS prescriber_credentials_kept_at TIMESTAMP;
