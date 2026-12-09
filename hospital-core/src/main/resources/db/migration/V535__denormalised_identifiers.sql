-- Prepare birth-plan patient snapshots for encrypted storage, without changing existing values.
ALTER TABLE clinical.birth_plans ALTER COLUMN patient_name TYPE TEXT;
