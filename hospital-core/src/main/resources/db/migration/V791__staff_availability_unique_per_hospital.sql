-- V791: one day record (day off, or working hours) per staff record AT A HOSPITAL, at the database level.
-- A staff record keeps its id when it moves to another hospital, and the days the hospital it left entered stay
-- on it. The service refused a second record for the same staff record and date whatever the hospital, so the
-- hospital the record joined could not enter its own day off or hours for a date the other one had used. The
-- service now asks per hospital; the database states the same rule: (hospital_id, staff_id, date) is unique.
-- The changelog never created a unique key on this table (the entity's (staff_id, date) one only ever existed in
-- the test schema), so until now two submits at once could store the same day twice.
--
-- Existing data: no day is lost. Where one hospital holds more than one record for the same staff record and
-- date, ONE is kept: an active record before an inactive one, then a day off before working hours (the day stays
-- closed rather than opening by accident), then the most recently updated. The others are copied as they are to
-- hospital.staff_availability_v791_duplicates and removed from the table; that table is created only when such
-- rows exist. Records of different hospitals for the same staff record and date are untouched: they are what
-- this migration allows. A (staff_id, date) key left by an older schema is dropped, as a constraint or an index.
-- Idempotent. No automated rollback: forward-only.
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM hospital.staff_availability
        GROUP BY hospital_id, staff_id, date
        HAVING COUNT(*) > 1
    ) THEN
        CREATE TABLE IF NOT EXISTS hospital.staff_availability_v791_duplicates
            (LIKE hospital.staff_availability);

        WITH ranked AS (
            SELECT id,
                   ROW_NUMBER() OVER (
                       PARTITION BY hospital_id, staff_id, date
                       ORDER BY is_active DESC, day_off DESC, updated_at DESC, id
                   ) AS position
            FROM hospital.staff_availability
        )
        INSERT INTO hospital.staff_availability_v791_duplicates
        SELECT a.*
        FROM hospital.staff_availability a
        JOIN ranked r ON r.id = a.id
        WHERE r.position > 1;

        DELETE FROM hospital.staff_availability a
        USING hospital.staff_availability_v791_duplicates d
        WHERE a.id = d.id;

        RAISE NOTICE 'V791: day records entered more than once by one hospital were moved to hospital.staff_availability_v791_duplicates';
    END IF;

    ALTER TABLE hospital.staff_availability DROP CONSTRAINT IF EXISTS uq_staff_availability_staff_date;
    DROP INDEX IF EXISTS hospital.uq_staff_availability_staff_date;

    CREATE UNIQUE INDEX IF NOT EXISTS uq_staff_availability_hospital_staff_date
        ON hospital.staff_availability (hospital_id, staff_id, date);
END $$;
