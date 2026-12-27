-- V792: a day record (working hours) the rota wrote for a shift is told from one the hospital entered.
-- Planning a shift on a day its hospital had not entered writes that day's working hours. Nothing said which
-- records were written that way, so they were never brought in line when the shift was cancelled or changed:
-- the day stayed held to the hours of a shift no longer on the rota (a cancelled 22:00-06:00 night still refused
-- daytime bookings), and nothing could remove it. hospital.staff_availability.written_for_shift marks them; the
-- application now keeps a marked record in line with the shifts left on its day and never touches the others.
--
-- Existing rows: a record is marked only when it is certain the rota wrote it: working hours with no note, and
-- a shift of the same hospital, staff record and date with exactly those hours that was created with it (the
-- two are written one after the other in one transaction; five seconds are allowed). Every other record stays
-- unmarked, that is, treated as entered by the hospital and never changed by a shift, including a record the
-- rota wrote for a shift later moved onto its day (it cannot be told from a hospital's own).
--
-- Of the records marked here, those of today or later with no shift left on the rota (every shift of that
-- hospital, staff record and date is cancelled) are the days still held by a cancelled shift: they are copied
-- as they are to hospital.staff_availability_v792_removed, created only when such rows exist, and removed. A
-- marked record whose day still has a shift is left as it is; the next change to that day's shifts aligns it.
-- Past days are not removed. Idempotent. No automated rollback: forward-only.
DO $$
BEGIN
    ALTER TABLE hospital.staff_availability
        ADD COLUMN IF NOT EXISTS written_for_shift BOOLEAN NOT NULL DEFAULT FALSE;

    UPDATE hospital.staff_availability a
    SET written_for_shift = TRUE
    WHERE a.written_for_shift = FALSE
      AND a.day_off = FALSE
      AND a.note IS NULL
      AND EXISTS (
          SELECT 1
          FROM hospital.staff_shifts s
          WHERE s.hospital_id = a.hospital_id
            AND s.staff_id = a.staff_id
            AND s.shift_date = a.date
            AND s.start_time = a.available_from
            AND s.end_time = a.available_to
            AND s.created_at >= a.created_at
            AND s.created_at < a.created_at + INTERVAL '5 seconds'
      );

    IF EXISTS (
        SELECT 1
        FROM hospital.staff_availability a
        WHERE a.written_for_shift = TRUE
          AND a.date >= CURRENT_DATE
          AND NOT EXISTS (
              SELECT 1
              FROM hospital.staff_shifts s
              WHERE s.hospital_id = a.hospital_id
                AND s.staff_id = a.staff_id
                AND s.shift_date = a.date
                AND s.status <> 'CANCELLED'
          )
    ) THEN
        CREATE TABLE IF NOT EXISTS hospital.staff_availability_v792_removed
            (LIKE hospital.staff_availability);

        INSERT INTO hospital.staff_availability_v792_removed
        SELECT a.*
        FROM hospital.staff_availability a
        WHERE a.written_for_shift = TRUE
          AND a.date >= CURRENT_DATE
          AND NOT EXISTS (
              SELECT 1
              FROM hospital.staff_shifts s
              WHERE s.hospital_id = a.hospital_id
                AND s.staff_id = a.staff_id
                AND s.shift_date = a.date
                AND s.status <> 'CANCELLED'
          );

        DELETE FROM hospital.staff_availability a
        USING hospital.staff_availability_v792_removed d
        WHERE a.id = d.id;

        RAISE NOTICE 'V792: day records still held by a cancelled shift were moved to hospital.staff_availability_v792_removed';
    END IF;
END $$;
