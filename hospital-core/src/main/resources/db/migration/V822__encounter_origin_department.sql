-- V822: QA R127-A-01. A bed move must not re-price the consultation.
--
-- A stay's visit follows the patient to the department of each new bed (department_id), and the
-- consultation tariff was read from that same column: a move to the observation ward billed the
-- emergency tariff, a move out of the emergency department dropped it.
--
-- origin_department_id keeps the department the visit was held in, written the first time a
-- transfer moves the visit. NULL means the visit never moved: its department is still the one
-- of its consultation. Additive and nullable; no existing row changes.

ALTER TABLE clinical.encounters
    ADD COLUMN IF NOT EXISTS origin_department_id UUID;

ALTER TABLE clinical.encounters
    DROP CONSTRAINT IF EXISTS fk_encounter_origin_department;

ALTER TABLE clinical.encounters
    ADD CONSTRAINT fk_encounter_origin_department
    FOREIGN KEY (origin_department_id) REFERENCES hospital.departments (id);

-- Only moved visits carry a value: a partial index keeps the department-in-use check cheap.
CREATE INDEX IF NOT EXISTS idx_encounters_origin_department
    ON clinical.encounters (origin_department_id)
    WHERE origin_department_id IS NOT NULL;

COMMENT ON COLUMN clinical.encounters.origin_department_id IS
    'The department the visit was held in, kept when a transfer first moves the visit; NULL while it never moved. Read for the consultation tariff.';
