-- =====================================================================
-- V691 — every patient record names its home hospital.
--
-- A record's home (the hospital that first registered it, and that
-- hospital's organisation) is now read only from the record itself
-- (clinical.patients.hospital_id, organization_id). Records created
-- before the home was stored on the record, and holding neither column,
-- take the hospital of their earliest registration (by registration
-- date, then creation), as the application read it until now, and that
-- hospital's organisation when it has one.
--
-- Idempotent: only rows where both columns are still NULL change, so a
-- re-run changes nothing. A record with no registration keeps no home.
-- Additive data change only; forward-only, no automated rollback.
-- =====================================================================
UPDATE clinical.patients p
SET hospital_id = first_registration.hospital_id,
    organization_id = h.organization_id
FROM (
    SELECT DISTINCT ON (r.patient_id) r.patient_id, r.hospital_id
    FROM clinical.patient_hospital_registrations r
    ORDER BY r.patient_id, r.registration_date ASC NULLS LAST, r.created_at ASC
) first_registration
JOIN hospital.hospitals h ON h.id = first_registration.hospital_id
WHERE first_registration.patient_id = p.id
  AND p.hospital_id IS NULL
  AND p.organization_id IS NULL;
