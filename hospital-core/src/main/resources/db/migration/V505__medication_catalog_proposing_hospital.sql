-- V505 (QA r82 D5156): the hospital a catalogue version was proposed from.
--
-- A hospital's pharmacist or administrator may now propose an entry for the national list (a platform version,
-- hospital_id NULL), which a platform administrator approves or refuses. The approver reads which hospital it
-- came from, and the proposing hospital follows its proposal in its own queue. proposed_by_hospital_id is the
-- hospital the author acted at when proposing; NULL when proposed from the platform's global view, and on every
-- version written before this migration (nothing is backfilled: the acting hospital was not recorded).
--
-- Additive and idempotent. Plain statements, no DO block. No automated rollback (forward-only).

ALTER TABLE clinical.medication_catalog_versions ADD COLUMN IF NOT EXISTS proposed_by_hospital_id UUID;

ALTER TABLE clinical.medication_catalog_versions
    DROP CONSTRAINT IF EXISTS fk_med_catalog_version_proposing_hospital;
ALTER TABLE clinical.medication_catalog_versions
    ADD CONSTRAINT fk_med_catalog_version_proposing_hospital FOREIGN KEY (proposed_by_hospital_id)
        REFERENCES hospital.hospitals (id);

-- A hospital's queue reads the national proposals it made.
CREATE INDEX IF NOT EXISTS idx_med_catalog_version_proposing_hospital
    ON clinical.medication_catalog_versions (proposed_by_hospital_id, status)
    WHERE hospital_id IS NULL;
