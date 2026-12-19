-- =====================================================================
-- V712 — busy screens: the indexes the desks' day reads need on visits,
-- appointments and coverage, and on the account every request looks up.
--
-- Measured on a made-up hospital of 50 000 patients and a year of activity
-- (BusyHospitalPerformanceIT): each of these reads went through the whole
-- table, on every open of the reception queue, the flow board, the doctor's
-- worklist and dashboard. The entities declare indexes on these columns
-- (@Table indexes), but the changelog never created them, so a database
-- built by Liquibase has none.
--
--   appointments (hospital_id, appointment_date): the day's appointments
--   appointments (staff_id, appointment_date): a doctor's day
--   encounters (appointment_id): the visit of each appointment
--   encounters (hospital_id, encounter_date): the day's walk-ins
--   encounters (hospital_id, status, encounter_date): visits still open from
--     an earlier day (the queue carries them)
--   encounters (staff_id, status): a doctor's visits in progress
--   patient_insurances (patient_id): a patient's coverage
--   users (upper(username)): the account of the signed-in user, read on every
--     request by its username in any case. The existing unique index is on
--     lower(username); the case-insensitive read compares upper(username),
--     so it read every account (patients' included) on every request.
--
-- Indexes only: no row and no result changes. Guarded with IF NOT EXISTS.
-- Forward-only: no automated rollback is declared.
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_appt_hospital_date
    ON clinical.appointments (hospital_id, appointment_date);

CREATE INDEX IF NOT EXISTS idx_appt_staff_date
    ON clinical.appointments (staff_id, appointment_date);

CREATE INDEX IF NOT EXISTS idx_encounter_appointment
    ON clinical.encounters (appointment_id);

CREATE INDEX IF NOT EXISTS idx_encounter_hospital_date
    ON clinical.encounters (hospital_id, encounter_date);

CREATE INDEX IF NOT EXISTS idx_encounter_hospital_status_date
    ON clinical.encounters (hospital_id, status, encounter_date);

CREATE INDEX IF NOT EXISTS idx_encounter_staff_status
    ON clinical.encounters (staff_id, status);

CREATE INDEX IF NOT EXISTS idx_pi_patient
    ON clinical.patient_insurances (patient_id);

CREATE INDEX IF NOT EXISTS idx_users_username_upper
    ON security.users (upper(username));
