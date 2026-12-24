-- =====================================================================
-- V743: one staff record per person AND hospital.
--
-- Until now an account had one staff record in all (V8, uq_staff_user_id).
-- Someone given a role at a second hospital got the role but no record
-- there: they could not prescribe or lead a visit, and their department
-- there had nowhere to be kept. A person now has one record per hospital.
--
-- No row changes: every existing row already satisfies the wider rule, and
-- nobody gets a record by this script. Someone already working at two
-- hospitals gets their second record when an administrator adds it.
-- The rule by account also served look-ups by account; a plain index
-- replaces it. Forward-only: once a second record exists, the old rule can
-- no longer be put back.
-- =====================================================================
CREATE UNIQUE INDEX IF NOT EXISTS uq_staff_user_hospital
    ON hospital.staff (user_id, hospital_id);

CREATE INDEX IF NOT EXISTS idx_staff_user
    ON hospital.staff (user_id);

ALTER TABLE hospital.staff DROP CONSTRAINT IF EXISTS uq_staff_user;

-- A person's two records carry one licence number. The entity declared this rule until now; no script made it, so
-- only a database whose tables Hibernate created has it.
ALTER TABLE hospital.staff DROP CONSTRAINT IF EXISTS uq_staff_license_user;

DROP INDEX IF EXISTS hospital.uq_staff_user_id;
