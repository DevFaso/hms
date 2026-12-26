-- V777: three additions from QA round 117 (blood bank and laboratory quality control).
--
-- 1. clinical.transfusion_crossmatches: a crossmatch result stands on the patient group and antibody screen it
--    was read against. When that group is corrected, or a later screen finds antibodies, the results still
--    being acted on are marked invalid (when, and why), so every screen shows them as to be redone. NULL on a
--    result that stands.
--
-- 2. clinical.transfusion_administrations: the vital signs taken at the bedside before the unit is started.
--    All optional: a missing set is shown as missing, it never refuses the start.
--
-- 3. lab.qc_events: whether the control could be judged (false when no target was set for the test and level:
--    such a run neither passes nor fails), and the lot of the target it was read against. Controls recorded
--    before this migration keep the decision they were given (evaluable = true).
--
-- Additive and idempotent. No automated rollback (forward-only).

ALTER TABLE clinical.transfusion_crossmatches ADD COLUMN IF NOT EXISTS invalidated_at timestamp;
ALTER TABLE clinical.transfusion_crossmatches ADD COLUMN IF NOT EXISTS invalidation_reason varchar(40);

ALTER TABLE clinical.transfusion_administrations ADD COLUMN IF NOT EXISTS baseline_temperature_c numeric(4,1);
ALTER TABLE clinical.transfusion_administrations ADD COLUMN IF NOT EXISTS baseline_heart_rate integer;
ALTER TABLE clinical.transfusion_administrations ADD COLUMN IF NOT EXISTS baseline_systolic integer;
ALTER TABLE clinical.transfusion_administrations ADD COLUMN IF NOT EXISTS baseline_diastolic integer;
ALTER TABLE clinical.transfusion_administrations ADD COLUMN IF NOT EXISTS baseline_respiratory_rate integer;
ALTER TABLE clinical.transfusion_administrations ADD COLUMN IF NOT EXISTS baseline_spo2 integer;

ALTER TABLE lab.qc_events ADD COLUMN IF NOT EXISTS evaluable boolean NOT NULL DEFAULT true;
ALTER TABLE lab.qc_events ADD COLUMN IF NOT EXISTS target_lot_number varchar(100);
