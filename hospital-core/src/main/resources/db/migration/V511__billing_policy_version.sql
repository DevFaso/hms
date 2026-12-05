-- V511: hospital.hospital_billing_policies carries a row version.
--
-- Two administrators saving the hospital's billing policy at the same moment must not overwrite each other
-- (a lowered refund approval threshold would be lost). The service refuses the save made on an older copy;
-- the version it compares is this column. Existing rows start at 0.
--
-- No DO block.

ALTER TABLE hospital.hospital_billing_policies
    ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
