-- V536: an index on the patient of a hospital registration.
--
-- Every patient search checks that the patient is registered at a hospital the
-- caller may see. The entity has declared idx_phr_patient since the table was
-- introduced, but no migration created it, so a database built by the
-- migrations looked the registration up by reading the whole table for each
-- candidate patient. Measured on 50 000 patients
-- (docs/qa/patient-search-performance.md).
--
-- Additive; no data changed. IF NOT EXISTS: a database whose schema was first
-- built from the entities already has it.
CREATE INDEX IF NOT EXISTS idx_phr_patient
    ON clinical.patient_hospital_registrations (patient_id);
